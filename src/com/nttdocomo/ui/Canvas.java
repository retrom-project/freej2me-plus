/*
	This file is part of FreeJ2ME.

	FreeJ2ME is free software: you can redistribute it and/or modify
	it under the terms of the GNU General Public License as published by
	the Free Software Foundation, either version 3 of the License, or
	(at your option) any later version.

	FreeJ2ME is distributed in the hope that it will be useful,
	but WITHOUT ANY WARRANTY; without even the implied warranty of
	MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
	GNU General Public License for more details.

	You should have received a copy of the GNU General Public License
	along with FreeJ2ME.  If not, see http://www.gnu.org/licenses/
*/
package com.nttdocomo.ui;

import org.recompile.mobile.Mobile;
import org.recompile.mobile.MobilePlatform;

public abstract class Canvas extends Frame 
{
	
	private boolean firstDrawn = false;

    public Canvas() 
    { 
        super(); 

        Mobile.log(Mobile.LOG_INFO, Canvas.class.getPackage().getName() + "." + Canvas.class.getSimpleName() + ": " + "Create I-Appli Canvas:" + width+", "+height);
    }

    public Graphics getGraphics() 
	{ 
		return platformImage.getDoJaGraphics(); 
	}

    public int getKeypadState() { return getKeypadState(0); }

	public int getKeypadState(int group) 
	{
		if (group < 0) { throw new IllegalArgumentException("group cannot be negative"); }
		
		return MobilePlatform.doJaKeyState;
	}

    public abstract void paint(Graphics g);

    public void processEvent(int type, int param) { }

    public void repaint() { repaint(0, 0, getWidth(), getHeight()); }

	public void repaint(final int x, final int y, final int width, final int height)
	{
		if(!Mobile.compatImmediateRepaints) 
		{	
			IApplication.display.postPaintRequest(new Runnable() 
			{
				@Override
				public void run() { repaintRequest(x, y, width, height); }
			}); 
		}
		else { repaintRequest(x, y, width, height); }
	}

	public void repaintRequest(final int x, final int y, final int width, final int height) 
	{

		if(!isShown()) { return; }

		firstDrawn = true; // So that setCurrent knows whether this canvas has been shown by the application before forcing a repaint of its own (we don't need to finalize the paint call)

		try 
		{ 
			graphics.reset(x, y, width, height);
			paint(graphics); 
		}
		catch (Exception e) 
		{
			Mobile.log(Mobile.LOG_ERROR, Canvas.class.getPackage().getName() + "." + Canvas.class.getSimpleName() + ": " + "Serious Exception hit in repaint(): " + e.getMessage());
			e.printStackTrace();
		}

		// Draw command bar whenever the canvas is not fullscreen, and always queue it to draw after the flush
		if (labelVisible) 
		{ 
			Mobile.getPlatform().setPostFlushDraw(new Runnable() 
			{
				@Override
				public void run() { paintCommandsBar(); }
			});
		}

		Mobile.getPlatform().flushGraphics(platformImage, x, y, width, height);
	}

	private void paintCommandsBar() 
	{
		// The command bar shouldn't influence canvas drawing operations, so it's added directly to the frontBuffer after swapping.
		javax.microedition.lcdui.Graphics graphics = Mobile.getPlatform().getLcdFrontbufferGraphics();

		final int fontHeight = Font.getDefaultFont().getHeight();
		final int pad = Font.fontPadding[Font.screenType];
		final int barHeight = fontHeight + pad;
		final int barTop = Mobile.lcdHeight - barHeight;
		final int cmdTextY = barTop + Math.max(2, pad);

		int restoreX = graphics.getTranslateX();
		int restoreY = graphics.getTranslateY();
		graphics.translate(-restoreX, -restoreY);
		int restoreClipX = graphics.getClipX();
		int restoreClipY = graphics.getClipY();
		int restoreClipW = graphics.getClipWidth();
		int restoreClipH = graphics.getClipHeight();
		javax.microedition.lcdui.Font restoreFont = graphics.getFont();
		int restoreColor = graphics.getColor();
		int restoreStroke = graphics.getStrokeStyle();
		try
		{
			graphics.setClip(0, 0, Mobile.lcdWidth, Mobile.lcdHeight);
			graphics.setFont(javax.microedition.lcdui.Font.getDefaultFont());
			graphics.setFont(Font.getDefaultFont());
			graphics.setStrokeStyle(javax.microedition.lcdui.Graphics.SOLID);

			// Fade the command bar if there's one second left to hide it
			long fadeStart = 1000000000L;
			if (MobilePlatform.timeToUnfocus < fadeStart)
			{
				graphics.setAlphaRGB(((byte)(0xFF * Math.max(0, Math.min(1, MobilePlatform.timeToUnfocus / 1000000000.0))) << 24) | Mobile.lcduiBGColor);
				graphics.fillRect(0, barTop, Mobile.lcdWidth, barHeight);
				graphics.setAlphaRGB(((byte)(0xFF * Math.max(0, Math.min(1, MobilePlatform.timeToUnfocus / 1000000000.0))) << 24) | Mobile.lcduiTextColor);
			}
			else
			{
				graphics.setAlphaRGB((0xFF << 24) | Mobile.lcduiBGColor);
				graphics.fillRect(0, barTop, Mobile.lcdWidth, barHeight);
				graphics.setAlphaRGB((0xFF << 24) | Mobile.lcduiTextColor);
			}

			graphics.drawLine(0, barTop, Mobile.lcdWidth, barTop);
			graphics.drawLine(Mobile.lcdWidth/2, barTop, Mobile.lcdWidth/2, Mobile.lcdHeight);

			// Command text drawing
			String leftLabel = softLabels[0] != null ? softLabels[0] : "";
			if (leftLabel.length() > 0)
			{
				graphics.drawString(leftLabel, Mobile.lcdWidth / 4, cmdTextY, javax.microedition.lcdui.Graphics.HCENTER | javax.microedition.lcdui.Graphics.TOP);
			}

			String rightLabel = softLabels[1] != null ? softLabels[1] : "";
			if (rightLabel.length() > 0)
			{
				graphics.drawString(rightLabel, 3 * Mobile.lcdWidth / 4, cmdTextY, javax.microedition.lcdui.Graphics.HCENTER | javax.microedition.lcdui.Graphics.TOP);
			}
		}
		finally
		{
			graphics.setAlphaRGB(restoreColor);
			graphics.setStrokeStyle(restoreStroke);
			graphics.setFont(restoreFont);
			graphics.setFont(Font.getDefaultFont());
			graphics.setClip(restoreClipX, restoreClipY, restoreClipW, restoreClipH);
			graphics.translate(restoreX, restoreY);
		}
	}

	public final boolean hasBeenDrawnAfterSet() { return firstDrawn; }
}