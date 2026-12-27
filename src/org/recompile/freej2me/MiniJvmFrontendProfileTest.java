package org.recompile.freej2me;

import java.util.HashMap;
import java.util.Map;

public final class MiniJvmFrontendProfileTest
{
	public static void main(String[] args)
	{
		Map<String, String> source = new HashMap<String, String>();
		source.put("width", "128");
		source.put("height", "144");
		source.put("fps", "30");
		source.put("phone", "Nokia");
		source.put("rotation", "90");
		source.put("sound", "off");
		source.put("m3g.backend", "webgl2");
		source.put("m3g.halfResolution", "on");
		source.put("midlet.number", "3");

		MiniJvmFrontend.Profile profile = MiniJvmFrontend.Profile.from(source, 240, 320, 60);
		Map<String, String> game = new HashMap<String, String>();
		Map<String, String> system = new HashMap<String, String>();
		profile.applyTo(game, system);

		check("128".equals(game.get("scrwidth")), "width");
		check("144".equals(game.get("scrheight")), "height");
		check("30".equals(game.get("fps")), "fps");
		check("Standard".equals(game.get("phone")), "Nokia alias");
		check("90".equals(game.get("rotate")), "rotation");
		check("off".equals(system.get("sound")), "sound");
		check("webgl2".equals(game.get("j2mewebm3gbackend")), "M3G backend");
		check("on".equals(game.get("spdhackm3ghalfres")), "M3G half resolution");
		check(profile.midletNumber == 3, "explicit manifest entry");

		source.put("width", "0");
		source.put("phone", "invalid");
		profile = MiniJvmFrontend.Profile.from(source, 240, 320, 60);
		check(profile.width == 240, "invalid width fallback");
		check("Standard".equals(profile.phone), "invalid phone fallback");
		source.put("midlet.number", "invalid");
		profile = MiniJvmFrontend.Profile.from(source, 240, 320, 60);
		check(profile.midletNumber == 0, "invalid entry falls back to interactive selection");

		// Verify 90/180/270 display sizing, pixel rotation, and inverse pointer mapping.
		check(MiniJvmFrontend.displayWidth(240, 320, 90) == 320, "displayWidth 90");
		check(MiniJvmFrontend.displayHeight(240, 320, 90) == 240, "displayHeight 90");
		check(MiniJvmFrontend.displayWidth(240, 320, 270) == 320, "displayWidth 270");
		check(MiniJvmFrontend.displayHeight(240, 320, 270) == 240, "displayHeight 270");
		check(MiniJvmFrontend.displayWidth(240, 320, 180) == 240, "displayWidth 180");
		check(MiniJvmFrontend.displayHeight(240, 320, 180) == 320, "displayHeight 180");

		java.awt.image.BufferedImage src = new java.awt.image.BufferedImage(2, 3, java.awt.image.BufferedImage.TYPE_INT_ARGB);
		src.setRGB(0, 0, 0xFF112233); // top-left
		src.setRGB(1, 0, 0xFF445566); // top-right
		src.setRGB(0, 2, 0xFF778899); // bottom-left
		java.awt.image.BufferedImage rot90 = MiniJvmFrontend.rotateImage(src, 90, null, null, null);
		check(rot90.getWidth() == 3 && rot90.getHeight() == 2, "rot90 dimensions");
		check(rot90.getRGB(2, 0) == 0xFF112233, "rot90 top-left -> top-right");
		check(rot90.getRGB(2, 1) == 0xFF445566, "rot90 top-right -> bottom-right");
		check(rot90.getRGB(0, 0) == 0xFF778899, "rot90 bottom-left -> top-left");

		java.awt.image.BufferedImage rot180 = MiniJvmFrontend.rotateImage(src, 180, null, null, null);
		check(rot180.getWidth() == 2 && rot180.getHeight() == 3, "rot180 dimensions");
		check(rot180.getRGB(1, 2) == 0xFF112233, "rot180 top-left -> bottom-right");

		java.awt.image.BufferedImage rot270 = MiniJvmFrontend.rotateImage(src, 270, null, null, null);
		check(rot270.getWidth() == 3 && rot270.getHeight() == 2, "rot270 dimensions");
		check(rot270.getRGB(0, 1) == 0xFF112233, "rot270 top-left -> bottom-left");
		check(rot270.getRGB(0, 0) == 0xFF445566, "rot270 top-right -> top-left");

		int[] p90 = MiniJvmFrontend.mapPointerCoords(2, 0, 3, 2, 2, 3, 90);
		check(p90[0] == 0 && p90[1] == 0, "pointer inverse 90 top-right -> (0,0)");
		int[] p180 = MiniJvmFrontend.mapPointerCoords(1, 2, 2, 3, 2, 3, 180);
		check(p180[0] == 0 && p180[1] == 0, "pointer inverse 180 bottom-right -> (0,0)");
		int[] p270 = MiniJvmFrontend.mapPointerCoords(0, 1, 3, 2, 2, 3, 270);
		check(p270[0] == 0 && p270[1] == 0, "pointer inverse 270 bottom-left -> (0,0)");
	}

	private static void check(boolean value, String label)
	{
		if (!value) { throw new AssertionError(label); }
	}
}
