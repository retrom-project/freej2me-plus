/*
 * This file is part of FreeJ2ME.
 *
 * FreeJ2ME is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version.
 */
package org.recompile.freej2me;

import java.awt.Canvas;
import java.awt.Frame;
import java.awt.Graphics;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.awt.image.BufferedImage;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.recompile.mobile.Mobile;
import org.recompile.mobile.MobilePlatform;

/**
 * Small frontend used by freej2meOnMinijvm and the browser runtime.
 *
 * <p>The regular {@link FreeJ2ME} frontend deliberately contains the full AWT
 * configuration UI. miniJVM only needs a framebuffer, input forwarding and a
 * deterministic way to start one application, so keeping that integration in
 * a separate frontend avoids making the emulator core depend on desktop-only
 * widgets.</p>
 */
public final class MiniJvmFrontend
{
	private final MobilePlatform platform;
	private final Frame frame;
	private final LcdCanvas lcd;
	private final int width;
	private final int height;

	public MiniJvmFrontend(String jarLocation, String dataPath)
	{
		this(jarLocation, dataPath, 240, 320, 60, Collections.<String, String>emptyMap());
	}

	public MiniJvmFrontend(String jarLocation, String dataPath, int width, int height, int frameRate)
	{
		this(jarLocation, dataPath, width, height, frameRate, Collections.<String, String>emptyMap());
	}

	public MiniJvmFrontend(String jarLocation, String dataPath, int width, int height, int frameRate,
			Map<String, String> settings)
	{
		if (jarLocation == null) { throw new NullPointerException("jarLocation"); }
		Profile profile = Profile.from(settings, width, height, frameRate);

		this.width = profile.width;
		this.height = profile.height;

		MobilePlatform.isMiniJvm = true;
		Mobile.textEncoding = Mobile.supportedEncodings[Mobile.ISO_8859_1];
		System.setProperty("file.encoding", Mobile.textEncoding);
		Mobile.lcdWidth = this.width;
		Mobile.lcdHeight = this.height;
		platform = new MobilePlatform(this.width, this.height);
		platform.dataPath = normalizeDataPath(dataPath);
		Mobile.setPlatform(platform, new Runnable()
		{
			public void run() { applySettings(); }
		});

		lcd = new LcdCanvas();
		lcd.setSize(this.width, this.height);
		installInputHandlers();

		frame = new Frame("FreeJ2ME-Plus");
		frame.setSize(this.width, this.height);
		frame.add(lcd);
		frame.setVisible(true);

		platform.setPainter(new Runnable()
		{
			public void run() { lcd.repaint(); }
		});

		if (!platform.load(normalizeJarLocation(jarLocation)))
		{
			throw new IllegalArgumentException("Unable to load J2ME application: " + jarLocation);
		}

		profile.applyTo(Mobile.config.settings, Mobile.config.sysSettings);
		applySettings();
		// platform.load() paints its own progress screen; READY must wait for
		// the first frame submitted by the MIDlet itself.
		MobilePlatform.resetReadinessSignals();
        platform.loader.setRequestedMidlet(profile.midletNumber);
        // Every application's constructor and startApp run outside the GUI/GLFW
        // caller. A valid MIDlet may keep startApp active for its entire life.
        Thread midletLauncher = new Thread(new Runnable() {
            public void run() { platform.runJar(); }
        }, "MIDlet-Launcher");
        midletLauncher.start();
	}

	/** Validated browser settings kept separate from the desktop config UI. */
	public static final class Profile
	{
		public final int width;
		public final int height;
		public final int frameRate;
		public final String phone;
		public final int rotation;
		public final boolean sound;
		public final String graphicsBackend;
		public final boolean halfResolution;
		public final int midletNumber;

		private Profile(int width, int height, int frameRate, String phone, int rotation,
				boolean sound, String graphicsBackend, boolean halfResolution,
				int midletNumber)
		{
			this.width = width;
			this.height = height;
			this.frameRate = frameRate;
			this.phone = phone;
			this.rotation = rotation;
			this.sound = sound;
			this.graphicsBackend = graphicsBackend;
			this.halfResolution = halfResolution;
			this.midletNumber = midletNumber;
		}

		public static Profile from(Map<String, String> source, int width, int height, int frameRate)
		{
			Map<String, String> values = source == null ? Collections.<String, String>emptyMap() : source;
			int resolvedWidth = boundedInt(values.get("width"), width > 0 ? width : 240, 1, 4096);
			int resolvedHeight = boundedInt(values.get("height"), height > 0 ? height : 320, 1, 4096);
			int resolvedFps = boundedInt(values.get("fps"), frameRate > 0 ? frameRate : 60, 1, 240);
			String phone = allowed(values.get("phone"), PHONE_VALUES, "Standard");
			if (phone.equals("Nokia")) { phone = "Standard"; }
			int rotation = allowedRotation(values.get("rotation"));
			boolean sound = !"off".equals(values.get("sound"));
			String backend = allowed(values.get("m3g.backend"), BACKEND_VALUES, "auto");
			boolean halfResolution = "on".equals(values.get("m3g.halfResolution"));
			int midletNumber = boundedInt(values.get("midlet.number"), 0, 0, 9999);
			return new Profile(resolvedWidth, resolvedHeight, resolvedFps, phone, rotation,
					sound, backend, halfResolution, midletNumber);
		}

		public void applyTo(Map<String, String> gameSettings, Map<String, String> systemSettings)
		{
			gameSettings.put("scrwidth", Integer.toString(width));
			gameSettings.put("scrheight", Integer.toString(height));
			gameSettings.put("fps", Integer.toString(frameRate));
			gameSettings.put("phone", phone);
			gameSettings.put("rotate", Integer.toString(rotation));
			gameSettings.put("spdhackm3ghalfres", halfResolution ? "on" : "off");
			gameSettings.put("j2mewebm3gbackend", graphicsBackend);
			System.setProperty("freej2me.m3g.backend", graphicsBackend);
			systemSettings.put("sound", sound ? "on" : "off");
		}

		private static int boundedInt(String value, int fallback, int minimum, int maximum)
		{
			try
			{
				int parsed = Integer.parseInt(value);
				return parsed >= minimum && parsed <= maximum ? parsed : fallback;
			}
			catch (Exception ignored) { return fallback; }
		}

		private static int allowedRotation(String value)
		{
			int rotation = boundedInt(value, 0, 0, 270);
			return rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270 ? rotation : 0;
		}

		private static String allowed(String value, String[] allowed, String fallback)
		{
			for (int index = 0; index < allowed.length; index++)
			{
				if (allowed[index].equals(value)) { return value; }
			}
			return fallback;
		}

		private static final String[] PHONE_VALUES = {
			"Standard", "Nokia", "NokiaKeyboard", "KDDI", "LG", "Motorola",
			"MotoTriplets", "MotoV8", "MotoA1000", "Sagem", "Siemens", "SKT"
		};
		private static final String[] BACKEND_VALUES = { "auto", "software", "webgl2" };
	}

	private static String normalizeDataPath(String path)
	{
		if (path == null || path.length() == 0) { return ""; }
		return path.endsWith("/") ? path : path + "/";
	}

	private static String normalizeJarLocation(String location)
	{
		if (location.startsWith("file:") || location.startsWith("http:") || location.startsWith("https:"))
		{
			return location;
		}
		return "file:" + location;
	}

	private void applySettings()
	{
		boolean rotated = Mobile.updateSettings();
		if (rotated || platform.lcdWidth != Mobile.lcdWidth || platform.lcdHeight != Mobile.lcdHeight)
		{
			platform.resizeLCD(Mobile.lcdWidth, Mobile.lcdHeight);
		}
		int targetW = displayWidth(Mobile.lcdWidth, Mobile.lcdHeight, Mobile.rotateDisplay);
		int targetH = displayHeight(Mobile.lcdWidth, Mobile.lcdHeight, Mobile.rotateDisplay);
		if (lcd != null && (lcd.getWidth() != targetW || lcd.getHeight() != targetH))
		{
			lcd.setSize(targetW, targetH);
		}
		if (frame != null && (frame.getWidth() != targetW || frame.getHeight() != targetH))
		{
			frame.setSize(targetW, targetH);
		}
	}

	static int displayWidth(int lcdWidth, int lcdHeight, int rotation)
	{
		return (rotation == 90 || rotation == 270) ? lcdHeight : lcdWidth;
	}

	static int displayHeight(int lcdWidth, int lcdHeight, int rotation)
	{
		return (rotation == 90 || rotation == 270) ? lcdWidth : lcdHeight;
	}

	static int[] mapPointerCoords(int x, int y, int dispW, int dispH, int lcdW, int lcdH, int rotation)
	{
		int safeDispW = Math.max(1, dispW);
		int safeDispH = Math.max(1, dispH);
		int clampedX = Math.max(0, Math.min(safeDispW - 1, x));
		int clampedY = Math.max(0, Math.min(safeDispH - 1, y));
		int lx;
		int ly;
		if (rotation == 90)
		{
			lx = clampedY * lcdW / safeDispH;
			ly = (safeDispW - 1 - clampedX) * lcdH / safeDispW;
		}
		else if (rotation == 180)
		{
			lx = (safeDispW - 1 - clampedX) * lcdW / safeDispW;
			ly = (safeDispH - 1 - clampedY) * lcdH / safeDispH;
		}
		else if (rotation == 270)
		{
			lx = (safeDispH - 1 - clampedY) * lcdW / safeDispH;
			ly = clampedX * lcdH / safeDispW;
		}
		else
		{
			lx = clampedX * lcdW / safeDispW;
			ly = clampedY * lcdH / safeDispH;
		}
		lx = Math.max(0, Math.min(Math.max(0, lcdW - 1), lx));
		ly = Math.max(0, Math.min(Math.max(0, lcdH - 1), ly));
		return new int[] { lx, ly };
	}

	static BufferedImage rotateImage(BufferedImage src, int rotation, BufferedImage scratch, int[] srcBuf, int[] dstBuf)
	{
		if (rotation == 0) { return src; }
		int w = src.getWidth();
		int h = src.getHeight();
		int dstW = displayWidth(w, h, rotation);
		int dstH = displayHeight(w, h, rotation);
		BufferedImage out = (scratch != null && scratch.getWidth() == dstW && scratch.getHeight() == dstH)
				? scratch
				: new BufferedImage(dstW, dstH, BufferedImage.TYPE_INT_ARGB);
		int count = w * h;
		int[] s = (srcBuf != null && srcBuf.length >= count) ? srcBuf : new int[count];
		int[] d = (dstBuf != null && dstBuf.length >= count) ? dstBuf : new int[count];
		src.getRGB(0, 0, w, h, s, 0, w);
		if (rotation == 90)
		{
			for (int sy = 0; sy < h; sy++)
			{
				int dx = h - 1 - sy;
				int sRow = sy * w;
				for (int sx = 0; sx < w; sx++)
				{
					d[sx * dstW + dx] = s[sRow + sx];
				}
			}
		}
		else if (rotation == 180)
		{
			for (int i = 0; i < count; i++)
			{
				d[count - 1 - i] = s[i];
			}
		}
		else if (rotation == 270)
		{
			for (int sy = 0; sy < h; sy++)
			{
				int sRow = sy * w;
				for (int sx = 0; sx < w; sx++)
				{
					d[(w - 1 - sx) * dstW + sy] = s[sRow + sx];
				}
			}
		}
		out.setRGB(0, 0, dstW, dstH, d, 0, dstW);
		return out;
	}

	private int mobileKeyIndex(int awtKeyCode)
	{
		for (int i = 0; i < Config.inputKeycodes.length; i++)
		{
			if (Config.inputKeycodes[i] == awtKeyCode)
			{
				return Mobile.getMobileKey(Mobile.convertAWTKeycode(i));
			}
		}
		return Integer.MIN_VALUE;
	}

	private void installInputHandlers()
	{
		final Set<Integer> heldKeys = new HashSet<Integer>();
		lcd.addKeyListener(new KeyListener()
		{
			public void keyPressed(KeyEvent event)
			{
				if (Mobile.isPaused)
				{
					synchronized (heldKeys) { heldKeys.clear(); }
					return;
				}
				int key = mobileKeyIndex(event.getKeyCode());
				if (key == Integer.MIN_VALUE) { return; }
				boolean repeated;
				synchronized (heldKeys)
				{
					repeated = !heldKeys.add(Integer.valueOf(key));
				}
				if (repeated) { MobilePlatform.keyRepeated(key); }
				else { MobilePlatform.keyPressed(key); }
			}

			public void keyReleased(KeyEvent event)
			{
				int key = mobileKeyIndex(event.getKeyCode());
				if (key == Integer.MIN_VALUE) { return; }
				synchronized (heldKeys)
				{
					heldKeys.remove(Integer.valueOf(key));
				}
				MobilePlatform.keyReleased(key);
			}

			public void keyTyped(KeyEvent event) { }
		});

		lcd.addMouseListener(new MouseListener()
		{
			public void mousePressed(MouseEvent event)
			{
				int[] p = mapPointer(event);
				MobilePlatform.pointerPressed(p[0], p[1]);
			}
			public void mouseReleased(MouseEvent event)
			{
				int[] p = mapPointer(event);
				MobilePlatform.pointerReleased(p[0], p[1]);
			}
			public void mouseClicked(MouseEvent event) { }
			public void mouseEntered(MouseEvent event) { }
			public void mouseExited(MouseEvent event) { }
		});

		lcd.addMouseMotionListener(new MouseMotionListener()
		{
			public void mouseDragged(MouseEvent event)
			{
				int[] p = mapPointer(event);
				MobilePlatform.pointerDragged(p[0], p[1]);
			}
			public void mouseMoved(MouseEvent event) { }
		});
	}

	private int[] mapPointer(MouseEvent event)
	{
		return mapPointerCoords(event.getX(), event.getY(), lcd.getWidth(), lcd.getHeight(),
				Mobile.lcdWidth, Mobile.lcdHeight, Mobile.rotateDisplay);
	}

	private final class LcdCanvas extends Canvas
	{
		private BufferedImage rotatedScratch;
		private int[] rotateSrcBuf;
		private int[] rotateDstBuf;

		public void paint(Graphics graphics)
		{
			if (platform.getLcdFrontbuffer() != null)
			{
				BufferedImage source = platform.getLcdFrontbuffer().getCanvas();
				if (Mobile.rotateDisplay == 0)
				{
					graphics.drawImage(source, 0, 0, getWidth(), getHeight(), null);
				}
				else
				{
					int count = source.getWidth() * source.getHeight();
					if (rotateSrcBuf == null || rotateSrcBuf.length < count)
					{
						rotateSrcBuf = new int[count];
						rotateDstBuf = new int[count];
					}
					rotatedScratch = rotateImage(source, Mobile.rotateDisplay, rotatedScratch, rotateSrcBuf, rotateDstBuf);
					graphics.drawImage(rotatedScratch, 0, 0, getWidth(), getHeight(), null);
				}
			}
		}

		public void update(Graphics graphics) { paint(graphics); }
	}
}
