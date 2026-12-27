package org.recompile.mobile;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.Alert;
import javax.microedition.lcdui.Display;
import javax.microedition.lcdui.Form;
import javax.microedition.lcdui.Graphics;
import javax.microedition.lcdui.TextField;

/** Exercises application callbacks through the actual Display event thread. */
public final class MiniJvmDisplayTransitionTest {
    public static void main(String[] args) {
        try {
            System.setProperty("file.encoding", Mobile.textEncoding);
            Mobile.maskIndex = 0;
            Mobile.setPlatform(new MobilePlatform(240, 320), new Runnable() { public void run() { } });
            final Display display = new Display();
            Mobile.setDisplay(display);
            final AtomicInteger shown = new AtomicInteger();
            final CountDownLatch painted = new CountDownLatch(1);
            Canvas self = new Canvas() {
                public void showNotify() {
                    if (shown.incrementAndGet() > 4) throw new AssertionError("recursive showNotify");
                    display.setCurrent(this);
                }
                protected void paint(Graphics graphics) { painted.countDown(); }
            };
            display.setCurrent(self);
            check(painted.await(2, TimeUnit.SECONDS), "self selection never painted");
            check(shown.get() == 1, "self selection repeated showNotify");
            final CountDownLatch finalPaint = new CountDownLatch(1);
            final AtomicInteger nested = new AtomicInteger();
            final Canvas destination = new Canvas() {
                public void showNotify() { nested.incrementAndGet(); }
                protected void paint(Graphics graphics) { finalPaint.countDown(); }
            };
            Canvas redirect = new Canvas() {
                public void showNotify() { display.setCurrent(destination); }
                protected void paint(Graphics graphics) { }
            };
            display.setCurrent(redirect);
            check(finalPaint.await(2, TimeUnit.SECONDS), "nested destination never painted");
            check(display.getCurrent() == destination && nested.get() == 1, "nested transition lost");
            final CountDownLatch hideRedirected = new CountDownLatch(1);
            final Canvas afterHide = new Canvas() {
                protected void paint(Graphics graphics) { hideRedirected.countDown(); }
            };
            Canvas redirectOnHide = new Canvas() {
                public void hideNotify() { display.setCurrent(afterHide); }
                protected void paint(Graphics graphics) { }
            };
            display.setCurrent(redirectOnHide);
            awaitCurrent(display, redirectOnHide);
            display.setCurrent(destination);
            check(hideRedirected.await(2, TimeUnit.SECONDS), "hide callback transition lost");
            check(display.getCurrent() == afterHide, "hide callback destination lost");

            final AtomicInteger supersededShows = new AtomicInteger();
            final Canvas superseded = new Canvas() {
                public void showNotify() { supersededShows.incrementAndGet(); }
                protected void paint(Graphics graphics) { }
            };
            final CountDownLatch overwritten = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() {
                display.setCurrent(superseded);
                display.setCurrent(destination);
                overwritten.countDown();
            }});
            check(overwritten.await(2, TimeUnit.SECONDS), "event callback did not execute");
            awaitCurrent(display, destination);
            check(supersededShows.get() == 0, "superseded request was executed");

            Alert dismissed = new Alert("Dismiss", "Test", null, null);
            display.setCurrent(dismissed, destination);
            awaitCurrent(display, dismissed);
            dismissed.defaultListener.commandAction(Alert.DISMISS_COMMAND, dismissed);
            awaitCurrent(display, destination);
            Alert timed = new Alert("Timed", "Test", null, null);
            display.setCurrent(timed, destination);
            awaitCurrent(display, timed);
            timed.setTimeout(100);
            awaitCurrent(display, destination);

            // Regression: a Canvas whose pending repaint is superseded by setCurrent(Form)
            // must clear its sticky needsRepaint flag AND stale Form pixels outside the Canvas's
            // drawn region must be cleared when switching back to the Canvas.
            final AtomicInteger roundTripPaints = new AtomicInteger();
            final CountDownLatch initialRoundTripPaint = new CountDownLatch(1);
            final CountDownLatch resumedPaint = new CountDownLatch(1);
            final CountDownLatch followUpPaint = new CountDownLatch(1);
            final Canvas roundTripCanvas = new Canvas() {
                protected void paint(Graphics graphics) {
                    // Simulate letterboxed Canvas (like 240x240 centered in 240x320) that does not paint y=0..40.
                    graphics.setColor(0x0000FF);
                    graphics.fillRect(0, 40, 240, 240);
                    int n = roundTripPaints.incrementAndGet();
                    if (n == 1) initialRoundTripPaint.countDown();
                    else if (n == 2) resumedPaint.countDown();
                    else if (n >= 3) followUpPaint.countDown();
                }
            };
            final Form inputForm = new Form("Input");
            inputForm.append(new TextField("Name", "", 16, TextField.ANY));
            display.setCurrent(roundTripCanvas);
            check(initialRoundTripPaint.await(2, TimeUnit.SECONDS), "roundTripCanvas initial paint missing");

            // Queue a repaint on the event thread and immediately transition to Form before it runs.
            final CountDownLatch transitionScheduled = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() {
                roundTripCanvas.repaint();
                display.setCurrent(inputForm);
                transitionScheduled.countDown();
            }});
            check(transitionScheduled.await(2, TimeUnit.SECONDS), "Form transition callback did not run");
            awaitCurrent(display, inputForm);
            // Wait for Form.render() to draw its title divider line into the shared backbuffer.
            final CountDownLatch formRendered = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() { formRendered.countDown(); } });
            check(formRendered.await(2, TimeUnit.SECONDS), "Form render barrier timed out");
            int titleDividerY = javax.microedition.lcdui.Font.getDefaultFont().getHeight()
                    + javax.microedition.lcdui.Font.fontPadding[javax.microedition.lcdui.Font.screenType];
            int formLinePixel = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer()[titleDividerY * 240 + 10];
            check((formLinePixel & 0xFFFFFF) != (Mobile.lcduiBGColor & 0xFFFFFF),
                    "expected Form title divider line at y=" + titleDividerY + " before returning to Canvas");

            // Return from Form to the original Canvas: paint must fire immediately, clear stale Form chrome, and keep responding.
            display.setCurrent(roundTripCanvas);
            awaitCurrent(display, roundTripCanvas);
            check(resumedPaint.await(2, TimeUnit.SECONDS), "Canvas stuck after returning from Form (sticky needsRepaint)");
            final CountDownLatch canvasFlushed = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() { canvasFlushed.countDown(); } });
            check(canvasFlushed.await(2, TimeUnit.SECONDS), "Canvas flush barrier timed out");
            int[] frontPixels = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
            int clearedHeaderPixel = frontPixels[titleDividerY * 240 + 10];
            check((clearedHeaderPixel & 0xFFFFFF) == (Mobile.lcduiBGColor & 0xFFFFFF),
                    "stale Form pixels leaked into Canvas letterbox header: 0x" + Integer.toHexString(clearedHeaderPixel));
            int canvasBodyPixel = frontPixels[160 * 240 + 120];
            check((canvasBodyPixel & 0xFFFFFF) == 0x0000FF,
                    "Canvas body did not render expected blue fill: 0x" + Integer.toHexString(canvasBodyPixel));
            roundTripCanvas.repaint();
            check(followUpPaint.await(2, TimeUnit.SECONDS), "Canvas follow-up repaint lost after returning from Form");

            // Regression: uncaught exception inside an application callback must not kill EventProcessing-Thread.
            final CountDownLatch afterThrow = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() {
                throw new RuntimeException("simulated MIDlet callback failure");
            }});
            display.callSerially(new Runnable() { public void run() {
                afterThrow.countDown();
            }});
            check(afterThrow.await(2, TimeUnit.SECONDS), "EventProcessing-Thread died after callback exception");

            System.out.println("Display self-selection, nested/hide callbacks, coalescing, Form round-trip repaint and Alert dismissal/timeout verified.");
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }
    private static void awaitCurrent(Display display, javax.microedition.lcdui.Displayable expected) throws Exception {
        long deadline = System.currentTimeMillis() + 2000;
        while (display.getCurrent() != expected && System.currentTimeMillis() < deadline) Thread.sleep(5);
        check(display.getCurrent() == expected, "display transition deadline exceeded");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
