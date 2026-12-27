package org.recompile.mobile;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.Alert;
import javax.microedition.lcdui.Command;
import javax.microedition.lcdui.Display;
import javax.microedition.lcdui.Font;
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

            // Regression: Canvas command bar must include fontPadding in height,
            // reset dirty frontbuffer graphics state, keep labels strictly below the
            // divider line without bottom clipping, and keep KDDI getHeight() consistent.
            final int fontH = Font.getDefaultFont().getHeight();
            final int pad = Font.fontPadding[Font.screenType];
            final int expectedBarH = fontH + pad;
            final int expectedBarTop = 320 - expectedBarH;
            final CountDownLatch cmdBarPainted = new CountDownLatch(1);
            final Canvas cmdCanvas = new Canvas() {
                protected void paint(Graphics graphics) {
                    graphics.setColor(0x00FF00);
                    graphics.fillRect(0, 0, 240, 320);
                    cmdBarPainted.countDown();
                }
            };
            cmdCanvas.addCommand(new Command("Back", Command.BACK, 1));
            cmdCanvas.addCommand(new Command("OK", Command.OK, 2));
            boolean prevKddi = Mobile.isKDDI;
            try {
                Mobile.isKDDI = true;
                check(cmdCanvas.getHeight() == 320 - expectedBarH,
                        "KDDI non-fullscreen Canvas.getHeight() mismatch: " + cmdCanvas.getHeight());
                cmdCanvas.setFullScreenMode(true);
                check(cmdCanvas.getHeight() == 320,
                        "KDDI fullscreen Canvas.getHeight() mismatch: " + cmdCanvas.getHeight());
                cmdCanvas.setFullScreenMode(false);
            } finally {
                Mobile.isKDDI = prevKddi;
            }
            // Dirty gcFrontbuffer with non-zero translate, tiny clip, and small font before painting.
            Graphics frontGc = Mobile.getPlatform().getLcdFrontbufferGraphics();
            frontGc.translate(25, 40);
            frontGc.setClip(0, 0, 10, 10);
            frontGc.setFont(Font.getFont(Font.FACE_SYSTEM, Font.STYLE_PLAIN, Font.SIZE_SMALL));
            MobilePlatform.showCommandBar();
            display.setCurrent(cmdCanvas);
            awaitCurrent(display, cmdCanvas);
            check(cmdBarPainted.await(2, TimeUnit.SECONDS), "cmdCanvas never painted");
            final CountDownLatch cmdBarFlushed = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() { cmdBarFlushed.countDown(); } });
            check(cmdBarFlushed.await(2, TimeUnit.SECONDS), "cmdCanvas flush barrier timed out");
            int[] cmdPixels = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
            check((cmdPixels[(expectedBarTop - 1) * 240 + 10] & 0xFFFFFF) == 0x00FF00,
                    "expected Canvas green immediately above command bar at y=" + (expectedBarTop - 1));
            check((cmdPixels[expectedBarTop * 240 + 10] & 0xFFFFFF) == (Mobile.lcduiTextColor & 0xFFFFFF),
                    "expected command bar divider line at y=" + expectedBarTop);
            int[] cmdLeftInk = findInkYRange(cmdPixels, 240, 10, 110, expectedBarTop + 1, 320, Mobile.lcduiBGColor);
            check(cmdLeftInk[0] > expectedBarTop + 1 && cmdLeftInk[1] < 320,
                    "Canvas command bar left label not cleanly inside [" + (expectedBarTop + 2) + "..319]: ["
                            + cmdLeftInk[0] + ".." + cmdLeftInk[1] + "]");
            int[] cmdRightInk = findInkYRange(cmdPixels, 240, 130, 230, expectedBarTop + 1, 320, Mobile.lcduiBGColor);
            check(cmdRightInk[0] > expectedBarTop + 1 && cmdRightInk[1] < 320,
                    "Canvas command bar right label not cleanly inside [" + (expectedBarTop + 2) + "..319]: ["
                            + cmdRightInk[0] + ".." + cmdRightInk[1] + "]");
            // Restore clean translation on frontbuffer graphics.
            frontGc.translate(-frontGc.getTranslateX(), -frontGc.getTranslateY());

            // Regression: Displayable title must not sit flush at y=0, and listCommands
            // Okay/Back labels must sit cleanly below the bottom divider line.
            final Form chromeForm = new Form("Title");
            chromeForm.addCommand(new Command("One", Command.OK, 1));
            chromeForm.addCommand(new Command("Two", Command.ITEM, 2));
            chromeForm.addCommand(new Command("Back", Command.BACK, 3));
            display.setCurrent(chromeForm);
            awaitCurrent(display, chromeForm);
            final CountDownLatch chromeRendered = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() { chromeRendered.countDown(); } });
            check(chromeRendered.await(2, TimeUnit.SECONDS), "chromeForm render barrier timed out");
            int[] formPixels = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
            int[] titleInk = findInkYRange(formPixels, 240, 40, 200, 0, expectedBarH, Mobile.lcduiBGColor);
            check(titleInk[0] >= 1 && titleInk[1] < expectedBarH,
                    "Form title ink must sit strictly inside [1.." + (expectedBarH - 1) + "]: ["
                            + titleInk[0] + ".." + titleInk[1] + "]");
            chromeForm.doLeftCommand(); // >2 commands -> enters listCommands mode ("Options" / "Okay" / "Back")
            final CountDownLatch listRendered = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() { listRendered.countDown(); } });
            check(listRendered.await(2, TimeUnit.SECONDS), "listCommands render barrier timed out");
            int[] listPixels = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
            int[] okayInk = findInkYRange(listPixels, 240, 10, 110, expectedBarTop + 1, 320, Mobile.lcduiBGColor);
            int[] backInk = findInkYRange(listPixels, 240, 130, 230, expectedBarTop + 1, 320, Mobile.lcduiBGColor);
            check(okayInk[0] > expectedBarTop + 1 && okayInk[1] < 320,
                    "listCommands 'Okay' ink out of range: [" + okayInk[0] + ".." + okayInk[1] + "]");
            check(backInk[0] > expectedBarTop + 1 && backInk[1] < 320,
                    "listCommands 'Back' ink out of range: [" + backInk[0] + ".." + backInk[1] + "]");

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
    private static int[] findInkYRange(int[] pixels, int stride, int x0, int x1, int y0, int y1, int bgRgb) {
        int bg = bgRgb & 0xFFFFFF;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (int y = y0; y < y1; y++) {
            int row = y * stride;
            for (int x = x0; x < x1; x++) {
                if ((pixels[row + x] & 0xFFFFFF) != bg) {
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        return new int[]{minY, maxY};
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
