package org.recompile.mobile;

import java.lang.reflect.Method;
import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.game.GameCanvas;

public final class MiniJvmKeyStateTest
{
	private MiniJvmKeyStateTest() { }

	public static void main(String[] args) throws Exception
	{
		Method update = MobilePlatform.class.getDeclaredMethod(
				"updateKeyState", Integer.TYPE, Boolean.TYPE);
		update.setAccessible(true);
		MobilePlatform.keyState = 0;

		update.invoke(null, Canvas.FIRE, Boolean.TRUE);
		assertState(GameCanvas.FIRE_PRESSED, "FIRE press");
		update.invoke(null, Canvas.FIRE, Boolean.FALSE);
		assertState(0, "FIRE release");
		update.invoke(null, Canvas.FIRE, Boolean.FALSE);
		assertState(0, "duplicate FIRE release");

		update.invoke(null, Canvas.LEFT, Boolean.TRUE);
		update.invoke(null, Canvas.FIRE, Boolean.TRUE);
		assertState(GameCanvas.LEFT_PRESSED | GameCanvas.FIRE_PRESSED, "multi-key press");
		update.invoke(null, Canvas.LEFT, Boolean.FALSE);
		assertState(GameCanvas.FIRE_PRESSED, "independent key release");

		Method vodafone = MobilePlatform.class.getDeclaredMethod(
				"updateVodafoneKeyState", Integer.TYPE, Boolean.TYPE);
		vodafone.setAccessible(true);
		MobilePlatform.vodafoneKeyState = 0;
		vodafone.invoke(null, Canvas.FIRE, Boolean.TRUE);
		if (MobilePlatform.vodafoneKeyState != (1 << 16)) throw new AssertionError("vodafone press");
		vodafone.invoke(null, Canvas.FIRE, Boolean.FALSE);
		vodafone.invoke(null, Canvas.FIRE, Boolean.FALSE);
		if (MobilePlatform.vodafoneKeyState != 0) throw new AssertionError("duplicate vodafone release toggled bit");

		Method doja = MobilePlatform.class.getDeclaredMethod(
				"updateDoJaKeyState", Integer.TYPE, Boolean.TYPE);
		doja.setAccessible(true);
		MobilePlatform.doJaKeyState = 0;
		doja.invoke(null, Canvas.FIRE, Boolean.TRUE);
		if (MobilePlatform.doJaKeyState != (1 << 0x14)) throw new AssertionError("doja press");
		doja.invoke(null, Canvas.FIRE, Boolean.FALSE);
		doja.invoke(null, Canvas.FIRE, Boolean.FALSE);
		if (MobilePlatform.doJaKeyState != 0) throw new AssertionError("duplicate doja release toggled bit");

		System.out.println("GameCanvas key-state transitions verified.");
	}

	private static void assertState(int expected, String operation)
	{
		if (MobilePlatform.keyState != expected)
			throw new AssertionError(operation + ": expected " + expected +
					", got " + MobilePlatform.keyState);
	}
}
