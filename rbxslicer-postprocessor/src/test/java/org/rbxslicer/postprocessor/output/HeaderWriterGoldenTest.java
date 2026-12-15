package org.rbxslicer.postprocessor.output;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.rbxslicer.postprocessor.IMacroSource;
import org.rbxslicer.postprocessor.settings.NozzleSettings;
import org.rbxslicer.postprocessor.settings.PostProcessorSettings;

/**
 * Byte-diffs {@link HeaderWriter}'s output against the real header captured from legacy for
 * rung A / {@code cura_2_colour_dice.gcode} (see
 * {@code src/test/resources/golden/expected/A_valveless/cura_2_colour_dice_robox.gcode} and its
 * {@code .manifest.json}). The macro body itself is fed back via a fixed {@link IMacroSource}
 * built from the golden file's own text — this module owns the wrapper/sentinel text and the
 * settings-echo lines, not macro resolution, so proving those two things byte-match is the right
 * scope for this module's own writer test.
 */
class HeaderWriterGoldenTest
{
	@Test
	void matchesGoldenHeaderForRungA_cura2ColourDice() throws IOException
	{
		List<String> macroBody = readMacroBodyFixture();
		IMacroSource fixedMacroSource = (name, headTypeCode, n0, n1, safety) -> macroBody;

		// Values read directly from cura_2_colour_dice.manifest.json / the golden header itself.
		PostProcessorSettings settings = new PostProcessorSettings(
				2, 0.4f, 0, 0, 0, 0, 0, false, false, false, 0.2f, 10,
				List.of(new NozzleSettings(24.6f, 0.5f)),
				Optional.of("1"), Optional.of("0.5"));

		StringWriter out = new StringWriter();
		BufferedGCodeWriter sink = new BufferedGCodeWriter(out);
		// Fixed clock matching the timestamp format legacy uses — the exact instant doesn't
		// matter since the golden comparison normalises that one line out, same as the capture
		// harness's own normalisation.
		HeaderWriter writer = new HeaderWriter(fixedMacroSource, () -> ZonedDateTime.now(ZoneOffset.UTC));

		// nozzle0/1HeatRequired, NOT "nozzle in use": legacy hardcodes both false for
		// non-DUAL_MATERIAL_HEAD heads (PostProcessor.java:378-379) — only DM heads derive them
		// from TimeAndVolumeCalcResult (M4). RBXDV-S3 is single-material, so both are false here,
		// which is exactly why the golden header has no nozzle-ejection-volume echo line at all.
		writer.prependPrePrintHeader(sink, "RBXDV-S3", settings, false, false, false);
		sink.flush();

		String actual = normaliseTimestamp(out.toString());
		String expected = normaliseTimestamp(readGoldenHeader());

		assertThat(actual).isEqualTo(expected);
	}

	private static String normaliseTimestamp(String text)
	{
		return text.replaceAll("(?m)^; Roboxised by the rbxslicer post processor on .*$",
				";<post-processed-on timestamp normalised out>");
	}

	private static List<String> readMacroBodyFixture() throws IOException
	{
		try (InputStream in = HeaderWriterGoldenTest.class
				.getResourceAsStream("/golden/fixtures/before_print_macro_body_dice.txt"))
		{
			String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			// Trailing newline from the file would otherwise produce a spurious empty element.
			String[] lines = content.split("\n", -1);
			return List.of(lines).subList(0, lines.length - 1);
		}
	}

	private static String readGoldenHeader() throws IOException
	{
		try (InputStream in = HeaderWriterGoldenTest.class
				.getResourceAsStream("/golden/expected/A_valveless/cura_2_colour_dice_robox.gcode"))
		{
			String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			int end = content.indexOf("; End of Pre print gcode\n") + "; End of Pre print gcode\n".length();
			return content.substring(0, end);
		}
	}
}
