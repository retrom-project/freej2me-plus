package org.recompile.mobile;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.jar.Attributes;
import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.Alert;
import javax.microedition.lcdui.Choice;
import javax.microedition.lcdui.Command;
import javax.microedition.lcdui.Display;
import javax.microedition.lcdui.Font;
import javax.microedition.lcdui.Form;
import javax.microedition.lcdui.Graphics;
import javax.microedition.lcdui.List;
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
            // Dirty gcFrontbuffer with non-zero translate, tiny clip, small font, custom color, and DOTTED stroke.
            Graphics frontGc = Mobile.getPlatform().getLcdFrontbufferGraphics();
            Font smallFont = Font.getFont(Font.FACE_SYSTEM, Font.STYLE_PLAIN, Font.SIZE_SMALL);
            frontGc.translate(25, 40);
            frontGc.setClip(0, 0, 10, 10);
            frontGc.setFont(smallFont);
            frontGc.setColor(0x123456);
            frontGc.setStrokeStyle(Graphics.DOTTED);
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
            checkSolidHorizontalLine(cmdPixels, 240, expectedBarTop, 0, 240, Mobile.lcduiTextColor,
                    "Canvas command bar divider line must be solid across full width");
            int[] cmdLeftInk = findInkYRange(cmdPixels, 240, 10, 110, expectedBarTop + 1, 320, Mobile.lcduiBGColor);
            check(cmdLeftInk[0] > expectedBarTop + 1 && cmdLeftInk[1] < 320,
                    "Canvas command bar left label not cleanly inside [" + (expectedBarTop + 2) + "..319]: ["
                            + cmdLeftInk[0] + ".." + cmdLeftInk[1] + "]");
            int[] cmdRightInk = findInkYRange(cmdPixels, 240, 130, 230, expectedBarTop + 1, 320, Mobile.lcduiBGColor);
            check(cmdRightInk[0] > expectedBarTop + 1 && cmdRightInk[1] < 320,
                    "Canvas command bar right label not cleanly inside [" + (expectedBarTop + 2) + "..319]: ["
                            + cmdRightInk[0] + ".." + cmdRightInk[1] + "]");
            // Verify paintCommandsBar restored ALL frontbuffer graphics state cleanly.
            check(frontGc.getTranslateX() == 25 && frontGc.getTranslateY() == 40,
                    "paintCommandsBar did not restore frontbuffer translate: (" + frontGc.getTranslateX() + "," + frontGc.getTranslateY() + ")");
            check(frontGc.getClipX() == 0 && frontGc.getClipY() == 0 && frontGc.getClipWidth() == 10 && frontGc.getClipHeight() == 10,
                    "paintCommandsBar did not restore frontbuffer clip: (" + frontGc.getClipX() + "," + frontGc.getClipY()
                            + "," + frontGc.getClipWidth() + "," + frontGc.getClipHeight() + ")");
            check(frontGc.getFont() == smallFont, "paintCommandsBar did not restore frontbuffer font");
            check((frontGc.getColor() & 0xFFFFFF) == 0x123456, "paintCommandsBar did not restore frontbuffer color");
            check(frontGc.getStrokeStyle() == Graphics.DOTTED, "paintCommandsBar did not restore frontbuffer strokeStyle");
            // Reset frontbuffer graphics back to clean defaults for subsequent tests.
            frontGc.translate(-frontGc.getTranslateX(), -frontGc.getTranslateY());
            frontGc.setClip(0, 0, 240, 320);
            frontGc.setFont(Font.getDefaultFont());
            frontGc.setStrokeStyle(Graphics.SOLID);

            // Regression: Displayable title must not sit flush at y=0, listCommands Okay/Back
            // must sit cleanly below divider, dirty DOTTED stroke must not leak into dividers,
            // and renderScreen() filling its full content area + mutating font/stroke must not
            // overwrite the bottom divider or corrupt the command bar.
            final Form chromeForm = new Form("Title") {
                public String renderScreen(int x, int y, int w, int h) {
                    graphics.setColor(0xFF00FF);
                    graphics.fillRect(x, y, w, h);
                    graphics.setFont(Font.getFont(Font.FACE_SYSTEM, Font.STYLE_PLAIN, Font.SIZE_SMALL));
                    graphics.setStrokeStyle(Graphics.DOTTED);
                    return "1 of 2";
                }
            };
            chromeForm.addCommand(new Command("One", Command.OK, 1));
            chromeForm.addCommand(new Command("Two", Command.ITEM, 2));
            chromeForm.addCommand(new Command("Back", Command.BACK, 3));
            chromeForm.graphics.setStrokeStyle(Graphics.DOTTED);
            display.setCurrent(chromeForm);
            awaitCurrent(display, chromeForm);
            final CountDownLatch chromeRendered = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() { chromeRendered.countDown(); } });
            check(chromeRendered.await(2, TimeUnit.SECONDS), "chromeForm render barrier timed out");
            int[] formPixels = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
            checkSolidHorizontalLine(formPixels, 240, expectedBarH, 0, 240, Mobile.lcduiTextColor,
                    "Form top divider line must be solid even when graphics entered with DOTTED stroke");
            checkSolidHorizontalLine(formPixels, 240, expectedBarTop, 0, 240, Mobile.lcduiTextColor,
                    "Form bottom divider line must remain solid and unclipped by renderScreen fill");
            check(chromeForm.graphics.getStrokeStyle() == Graphics.DOTTED,
                    "Displayable.render did not restore incoming strokeStyle");
            chromeForm.graphics.setStrokeStyle(Graphics.SOLID);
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

            // Regression: List highlighted item text must be vertically centered inside its row highlight.
            final List choiceList = new List("Menu", Choice.IMPLICIT);
            choiceList.append("Alpha", null);
            choiceList.append("Beta", null);
            display.setCurrent(choiceList);
            awaitCurrent(display, choiceList);
            final CountDownLatch choiceRendered = new CountDownLatch(1);
            display.callSerially(new Runnable() { public void run() { choiceRendered.countDown(); } });
            check(choiceRendered.await(2, TimeUnit.SECONDS), "choiceList render barrier timed out");
            int[] choicePixels = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
            int listRowTop = expectedBarH + pad + pad; // contentTop + itemPadding
            int[] listItemInk = findInkYRange(choicePixels, 240, 20, 220, listRowTop, listRowTop + expectedBarH, Mobile.lcduiTextColor);
            check(listItemInk[0] > listRowTop && listItemInk[1] < listRowTop + expectedBarH,
                    "List highlighted item text not cleanly inside [" + (listRowTop + 1) + ".." + (listRowTop + expectedBarH - 1)
                            + "]: [" + listItemInk[0] + ".." + listItemInk[1] + "]");

            // Regression: DoJa com.nttdocomo.ui.Canvas.paintCommandsBar must reset dirty frontbuffer
            // state, draw solid divider + centered labels, handle null softLabels[1], and restore state.
            boolean prevDoJa = Mobile.isDoJa;
            try {
                Mobile.isDoJa = true;
                final CountDownLatch dojaInitialPaint = new CountDownLatch(1);
                final com.nttdocomo.ui.Canvas dojaCanvas = new com.nttdocomo.ui.Canvas() {
                    public void paint(com.nttdocomo.ui.Graphics g) {
                        g.setColor(0x00FF00);
                        g.fillRect(0, 0, 240, 320);
                        dojaInitialPaint.countDown();
                    }
                };
                com.nttdocomo.ui.Display.setCurrent(dojaCanvas);
                check(dojaInitialPaint.await(2, TimeUnit.SECONDS), "dojaCanvas initial paint timed out");
                final CountDownLatch dojaIdle = new CountDownLatch(1);
                com.nttdocomo.ui.IApplication.display.postPaintRequest(new Runnable() {
                    public void run() { dojaIdle.countDown(); }
                });
                check(dojaIdle.await(2, TimeUnit.SECONDS), "dojaCanvas idle barrier timed out");
                dojaCanvas.setSoftLabel(com.nttdocomo.ui.Frame.SOFT_KEY_1, "Menu");
                dojaCanvas.setSoftLabel(com.nttdocomo.ui.Frame.SOFT_KEY_2, null);
                frontGc.translate(18, 22);
                frontGc.setClip(0, 0, 12, 12);
                frontGc.setFont(smallFont);
                frontGc.setColor(0x654321);
                frontGc.setStrokeStyle(Graphics.DOTTED);
                MobilePlatform.showCommandBar();
                dojaCanvas.repaintRequest(0, 0, 240, 320);
                int dojaFontH = com.nttdocomo.ui.Font.getDefaultFont().getHeight();
                int dojaBarH = dojaFontH + com.nttdocomo.ui.Font.fontPadding[com.nttdocomo.ui.Font.screenType];
                int dojaBarTop = 320 - dojaBarH;
                int[] dojaPixels = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
                checkSolidHorizontalLine(dojaPixels, 240, dojaBarTop, 0, 240, Mobile.lcduiTextColor,
                        "DoJa command bar divider must be solid");
                int[] dojaLeftInk = findInkYRange(dojaPixels, 240, 10, 110, dojaBarTop + 1, 320, Mobile.lcduiBGColor);
                check(dojaLeftInk[0] > dojaBarTop + 1 && dojaLeftInk[1] < 320,
                        "DoJa left softkey ink out of range: [" + dojaLeftInk[0] + ".." + dojaLeftInk[1] + "]");
                check(frontGc.getTranslateX() == 18 && frontGc.getTranslateY() == 22,
                        "DoJa paintCommandsBar did not restore translate");
                check(frontGc.getClipWidth() == 12 && frontGc.getClipHeight() == 12,
                        "DoJa paintCommandsBar did not restore clip size");
                check(frontGc.getStrokeStyle() == Graphics.DOTTED,
                        "DoJa paintCommandsBar did not restore strokeStyle");
                // Also verify both softkeys populated
                dojaCanvas.setSoftLabel(com.nttdocomo.ui.Frame.SOFT_KEY_2, "Back");
                dojaCanvas.repaintRequest(0, 0, 240, 320);
                int[] dojaRightInk = findInkYRange(Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer(),
                        240, 130, 230, dojaBarTop + 1, 320, Mobile.lcduiBGColor);
                check(dojaRightInk[0] > dojaBarTop + 1 && dojaRightInk[1] < 320,
                        "DoJa right softkey ink out of range: [" + dojaRightInk[0] + ".." + dojaRightInk[1] + "]");
                frontGc.translate(-frontGc.getTranslateX(), -frontGc.getTranslateY());
                frontGc.setClip(0, 0, 240, 320);
                frontGc.setFont(Font.getDefaultFont());
                frontGc.setStrokeStyle(Graphics.SOLID);
            } finally {
                Mobile.isDoJa = prevDoJa;
            }

            // Regression: MIDletLoader.render() multi-MIDlet picker must render solid top/bottom dividers,
            // properly padded highlight rows (no descender overflow), and scrollbar clipped above bottom bar.
            verifyMidletLoaderRender(240, 320, false);
            verifyMidletLoaderRender(176, 140, true);

            // Regression: Small screens (screenType=0: 96x65, screenType=2: 176x208) must keep command bar
            // labels cleanly below the divider line without clipping at the bottom edge.
            verifySmallScreenChrome(96, 65, 0);
            verifySmallScreenChrome(176, 208, 2);

            // Restore 240x320 platform dimensions before final event-thread check.
            Mobile.lcdWidth = 240;
            Mobile.lcdHeight = 320;
            Mobile.getPlatform().resizeLCD(240, 320);
            Mobile.setDisplay(display);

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
    private static void checkSolidHorizontalLine(int[] pixels, int stride, int y, int x0, int x1, int expectedRgb, String message) {
        int exp = expectedRgb & 0xFFFFFF;
        int row = y * stride;
        for (int x = x0; x < x1; x++) {
            if ((pixels[row + x] & 0xFFFFFF) != exp) {
                throw new AssertionError(message + " (mismatch at x=" + x + ", y=" + y
                        + ": got 0x" + Integer.toHexString(pixels[row + x] & 0xFFFFFF)
                        + " expected 0x" + Integer.toHexString(exp) + ")");
            }
        }
    }

    private static void verifyMidletLoaderRender(int w, int h, boolean expectScrollbar) throws Exception {
        File tmpJar = File.createTempFile("midlet-loader-chrome-test-", ".jar");
        try {
            Manifest mf = new Manifest();
            Attributes attrs = mf.getMainAttributes();
            attrs.put(Attributes.Name.MANIFEST_VERSION, "1.0");
            attrs.putValue("MIDlet-Name", "PickerTest");
            attrs.putValue("MIDlet-Vendor", "Test");
            attrs.putValue("MIDlet-Version", "1.0");
            for (int i = 1; i <= 9; i++) {
                attrs.putValue("MIDlet-" + i, "PlayGame" + i + ", , Midlet" + i);
            }
            JarOutputStream jos = new JarOutputStream(new FileOutputStream(tmpJar), mf);
            jos.close();

            Mobile.lcdWidth = w;
            Mobile.lcdHeight = h;
            Mobile.getPlatform().resizeLCD(w, h);
            Graphics backGc = MobilePlatform.getLcdBackbuffer().getMIDPGraphics();
            backGc.translate(15, 20);
            backGc.setStrokeStyle(Graphics.DOTTED);
            MIDletLoader loader = new MIDletLoader(tmpJar.toURI().toURL(), Collections.<String, String>emptyMap());
            try {
                loader.start();
                if (expectScrollbar) {
                    // Scroll to the last item so scrollbar reaches its lowest Y position and would overflow
                    // into the bottom bar if scrollableHeight were miscalculated.
                    for (int k = 0; k < 8; k++) { MIDletLoader.keyPress(Canvas.DOWN); }
                }
                int fontH = Font.getDefaultFont().getHeight();
                int pad = Font.fontPadding[Font.screenType];
                int titleH = fontH + pad;
                int bottomBarTop = h - titleH;
                int listTop = titleH + pad;
                int[] pixels = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
                checkSolidHorizontalLine(pixels, w, titleH, 0, w, Mobile.lcduiTextColor,
                        "MIDletLoader top divider must be solid");
                checkSolidHorizontalLine(pixels, w, bottomBarTop, 0, w, Mobile.lcduiTextColor,
                        "MIDletLoader bottom divider must be solid and untouched by scrollbar");
                int[] topInk = findInkYRange(pixels, w, 10, w - 10, 0, titleH, Mobile.lcduiBGColor);
                check(topInk[0] >= 1 && topInk[1] < titleH,
                        "MIDletLoader title ink out of [1.." + (titleH - 1) + "]: [" + topInk[0] + ".." + topInk[1] + "]");
                int[] botInk = findInkYRange(pixels, w, 10, w - 10, bottomBarTop + 1, h, Mobile.lcduiBGColor);
                check(botInk[0] > bottomBarTop + 1 && botInk[1] < h,
                        "MIDletLoader bottom hint ink out of [" + (bottomBarTop + 2) + ".." + (h - 1)
                                + "]: [" + botInk[0] + ".." + botInk[1] + "]");
                if (!expectScrollbar) {
                    int[] itemInk = findInkYRange(pixels, w, 20, w - 20, listTop, listTop + titleH, Mobile.lcduiTextColor);
                    check(itemInk[0] > listTop && itemInk[1] < listTop + titleH,
                            "MIDletLoader selected item ink not cleanly inside highlight [" + (listTop + 1) + ".."
                                    + (listTop + titleH - 1) + "]: [" + itemInk[0] + ".." + itemInk[1] + "]");
                } else {
                    int scrollColor = Mobile.lcduiStrokeColor & 0xFFFFFF;
                    boolean sawScrollbarInList = false;
                    for (int y = listTop; y < bottomBarTop; y++) {
                        if ((pixels[y * w + (w - 1)] & 0xFFFFFF) == scrollColor) { sawScrollbarInList = true; break; }
                    }
                    check(sawScrollbarInList, "MIDletLoader scrollbar expected on right edge in [" + listTop + ".." + (bottomBarTop - 1) + "]");
                    for (int y = bottomBarTop; y < h; y++) {
                        check((pixels[y * w + (w - 1)] & 0xFFFFFF) != scrollColor,
                                "MIDletLoader scrollbar overflowed into bottom bar at y=" + y);
                    }
                }
                check(backGc.getTranslateX() == 15 && backGc.getTranslateY() == 20,
                        "MIDletLoader.render did not restore translate");
                check(backGc.getStrokeStyle() == Graphics.DOTTED,
                        "MIDletLoader.render did not restore strokeStyle");
            } finally {
                backGc.translate(-backGc.getTranslateX(), -backGc.getTranslateY());
                backGc.setStrokeStyle(Graphics.SOLID);
                loader.close();
            }
        } finally {
            tmpJar.delete();
        }
    }

    private static void verifySmallScreenChrome(final int w, final int h, int expectedScreenType) throws Exception {
        Mobile.lcdWidth = w;
        Mobile.lcdHeight = h;
        Mobile.getPlatform().resizeLCD(w, h);
        final Display smallDisplay = new Display();
        Mobile.setDisplay(smallDisplay);
        check(Font.screenType == expectedScreenType,
                "Expected screenType=" + expectedScreenType + " for " + w + "x" + h + ", got " + Font.screenType);
        final int fontH = Font.getDefaultFont().getHeight();
        final int pad = Font.fontPadding[Font.screenType];
        final int barH = fontH + pad;
        final int barTop = h - barH;
        final CountDownLatch painted = new CountDownLatch(1);
        Canvas c = new Canvas() {
            protected void paint(Graphics g) {
                g.setColor(0x00FF00);
                g.fillRect(0, 0, w, h);
                painted.countDown();
            }
        };
        c.addCommand(new Command("OK", Command.OK, 1));
        c.addCommand(new Command("Back", Command.BACK, 2));
        MobilePlatform.showCommandBar();
        smallDisplay.setCurrent(c);
        awaitCurrent(smallDisplay, c);
        check(painted.await(2, TimeUnit.SECONDS), "small-screen Canvas never painted (" + w + "x" + h + ")");
        final CountDownLatch flushed = new CountDownLatch(1);
        smallDisplay.callSerially(new Runnable() { public void run() { flushed.countDown(); } });
        check(flushed.await(2, TimeUnit.SECONDS), "small-screen Canvas flush timed out");
        int[] px = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
        checkSolidHorizontalLine(px, w, barTop, 0, w, Mobile.lcduiTextColor,
                "small-screen (" + w + "x" + h + ") command bar divider must be solid");
        int[] leftInk = findInkYRange(px, w, 2, w / 2 - 1, barTop + 1, h, Mobile.lcduiBGColor);
        int[] rightInk = findInkYRange(px, w, w / 2 + 1, w - 2, barTop + 1, h, Mobile.lcduiBGColor);
        check(leftInk[0] > barTop + 1 && leftInk[1] < h,
                "small-screen (" + w + "x" + h + ") left command ink out of range: [" + leftInk[0] + ".." + leftInk[1] + "]");
        check(rightInk[0] > barTop + 1 && rightInk[1] < h,
                "small-screen (" + w + "x" + h + ") right command ink out of range: [" + rightInk[0] + ".." + rightInk[1] + "]");

        Form f = new Form("Hi");
        f.addCommand(new Command("A", Command.OK, 1));
        f.addCommand(new Command("B", Command.ITEM, 2));
        f.addCommand(new Command("Back", Command.BACK, 3));
        smallDisplay.setCurrent(f);
        awaitCurrent(smallDisplay, f);
        final CountDownLatch fDone = new CountDownLatch(1);
        smallDisplay.callSerially(new Runnable() { public void run() { fDone.countDown(); } });
        check(fDone.await(2, TimeUnit.SECONDS), "small-screen Form render timed out");
        int[] fPx = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
        checkSolidHorizontalLine(fPx, w, barH, 0, w, Mobile.lcduiTextColor,
                "small-screen Form top divider must be solid");
        checkSolidHorizontalLine(fPx, w, barTop, 0, w, Mobile.lcduiTextColor,
                "small-screen Form bottom divider must be solid");
        int[] tInk = findInkYRange(fPx, w, 2, w - 2, 0, barH, Mobile.lcduiBGColor);
        check(tInk[0] >= 1 && tInk[1] < barH,
                "small-screen (" + w + "x" + h + ") Form title ink out of range: [" + tInk[0] + ".." + tInk[1] + "]");
        f.doLeftCommand();
        final CountDownLatch lDone = new CountDownLatch(1);
        smallDisplay.callSerially(new Runnable() { public void run() { lDone.countDown(); } });
        check(lDone.await(2, TimeUnit.SECONDS), "small-screen listCommands timed out");
        int[] lPx = Mobile.getPlatform().getLcdFrontbuffer().getDataBuffer();
        int[] lOk = findInkYRange(lPx, w, 2, w / 2 - 1, barTop + 1, h, Mobile.lcduiBGColor);
        int[] lBack = findInkYRange(lPx, w, w / 2 + 1, w - 2, barTop + 1, h, Mobile.lcduiBGColor);
        check(lOk[0] > barTop + 1 && lOk[1] < h,
                "small-screen (" + w + "x" + h + ") listCommands Okay ink out of range: [" + lOk[0] + ".." + lOk[1] + "]");
        check(lBack[0] > barTop + 1 && lBack[1] < h,
                "small-screen (" + w + "x" + h + ") listCommands Back ink out of range: [" + lBack[0] + ".." + lBack[1] + "]");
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
