package org.rbxslicer.postprocessor;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.rbxslicer.postprocessor.output.BufferedGCodeWriter;
import org.rbxslicer.postprocessor.settings.CameraTriggerInfo;
import org.rbxslicer.postprocessor.settings.HeadType;
import org.rbxslicer.postprocessor.settings.NozzleSettings;
import org.rbxslicer.postprocessor.settings.PostProcessorSettings;
import org.rbxslicer.postprocessor.settings.PrinterInfo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * End-to-end byte-diff of {@link PostProcessor#processInput} against real captured legacy output
 * — the M5 gate (golden rungs A/B/C, all 3 fixtures each = 9 cases; rung B's byte-diff was
 * deferred from M3 to here, alongside rung C, per {@code PORTING_LEDGER.md}).
 *
 * <p>Settings are read from each fixture's {@code .manifest.json} (not hand-transcribed) so this
 * test can't silently drift from what was actually captured. The {@code before_print}/
 * {@code after_print} macro bodies are sliced directly out of the golden {@code _robox.gcode}
 * file itself and fed back via a fixed {@link IMacroSource} — this module owns the wrapper text
 * and per-node rendering, not macro resolution (§19 decision 6), so proving those two things are
 * byte-exact against a real capture is the right scope for this test.
 *
 * <p>{@code associatedExtruders} (tool number → extruder letter) comes from each head's real
 * {@code .roboxhead} definition, confirmed by direct inspection rather than assumed:
 * {@code RBXDV-S3} has one nozzle wired to {@code E}; {@code RBX01-SM} has two nozzle positions
 * both wired to {@code E}; {@code RBX01-DM} has nozzle 0 wired to {@code D} and nozzle 1 to
 * {@code E}.
 */
class GoldenPipelineTest
{
	private static final Pattern HEADER_TIMESTAMP =
			Pattern.compile("(?m)^; Roboxised by the rbxslicer post processor on .*$");
	private static final String[] FIXTURES = {"complexTest", "curaTwoObjects", "cura_2_colour_dice"};

	@TestFactory
	Stream<DynamicTest> rungA_valveless() throws IOException
	{
		return rungTests("A_valveless", HeadType.SINGLE_MATERIAL_HEAD, List.of("E"), false);
	}

	@TestFactory
	Stream<DynamicTest> rungB_smValved() throws IOException
	{
		return rungTests("B_sm_valved", HeadType.SINGLE_MATERIAL_HEAD, List.of("E", "E"), false);
	}

	@TestFactory
	Stream<DynamicTest> rungC_dmValved() throws IOException
	{
		return rungTests("C_dm_valved", HeadType.DUAL_MATERIAL_HEAD, List.of("D", "E"), true);
	}

	private Stream<DynamicTest> rungTests(String rungDir, HeadType headType, List<String> associatedExtruders, boolean bothExtrudersFitted)
			throws IOException
	{
		List<DynamicTest> tests = new ArrayList<>();
		for (String fixture : FIXTURES)
		{
			tests.add(DynamicTest.dynamicTest(rungDir + "/" + fixture,
					() -> runAndDiff(rungDir, fixture, headType, associatedExtruders, bothExtrudersFitted)));
		}
		return tests.stream();
	}

	private void runAndDiff(
			String rungDir, String fixtureName, HeadType headType, List<String> associatedExtruders, boolean bothExtrudersFitted)
			throws IOException
	{
		String golden = readClasspathText("/golden/expected/" + rungDir + "/" + fixtureName + "_robox.gcode");
		JsonNode manifest = new ObjectMapper().readTree(
				requireResource("/golden/expected/" + rungDir + "/" + fixtureName + ".manifest.json"));

		PostProcessorSettings settings = settingsFrom(manifest);
		PostProcessorFeatureSet featureSet = featureSetFrom(manifest);
		// the captures are legacy output, which charges time for redundant tool selects (ledger N-15)
		featureSet.enableFeature(PostProcessorFeature.CHARGE_REDUNDANT_TOOL_SELECTS);
		String headTypeCode = manifest.get("headTypeCode").asText();

		IMacroSource fixedMacroSource = (name, code, n0, n1, safety) ->
				extractMacroBody(golden, name.equals("before_print") ? "Pre print gcode" : "Post print gcode");

		PostProcessor postProcessor = new PostProcessor(
				"GOLDEN-" + fixtureName,
				"golden-" + fixtureName,
				manifest.get("profileName").asText(),
				featureSet,
				settings,
				headType,
				headTypeCode,
				associatedExtruders,
				new PrinterInfo(0, 0, 0, true, bothExtrudersFitted || headType != HeadType.DUAL_MATERIAL_HEAD),
				Map.of(0, 0, 1, 1),
				new CameraTriggerInfo(false, false, 0, 0),
				false,
				fixedMacroSource,
				sequentialIdGenerator());

		String input = readClasspathText("/golden/input/" + fixtureName + ".gcode");
		StringWriter outWriter = new StringWriter();
		BufferedGCodeWriter sink = new BufferedGCodeWriter(outWriter);

		RoboxiserResult result;
		try (BufferedReader reader = new BufferedReader(new StringReader(input)))
		{
			result = postProcessor.processInput(reader, sink, () -> false, percent ->
			{
			});
		}
		sink.flush();

		assertThat(result.isSuccess()).as("PostProcessor run must succeed").isTrue();

		String actual = HEADER_TIMESTAMP.matcher(outWriter.toString())
				.replaceAll(";<post-processed-on timestamp normalised out>");
		String expected = HEADER_TIMESTAMP.matcher(golden)
				.replaceAll(";<post-processed-on timestamp normalised out>");

		assertThat(realiasSequentialIds(actual)).isEqualTo(realiasSequentialIds(expected));

		String expectedStats = readClasspathText("/golden/expected/" + rungDir + "/" + fixtureName + ".statistics");
		StringWriter statsOut = new StringWriter();
		try (BufferedGCodeWriter statsSink = new BufferedGCodeWriter(statsOut))
		{
			result.getPrintJobStatistics().writeStatisticsToFile(statsSink);
		}
		assertThat(statsOut.toString()).isEqualTo(expectedStats);
	}

	/**
	 * Re-aliases every {@code ID<nnn>} token to sequential aliases in first-occurrence-in-text
	 * order, mirroring the golden capture harness's own hex-ID normalisation. Needed because the
	 * ID generator's counter still advances on a {@code copyClose} attempt that throws (matching
	 * legacy's own random-ID generator, called unconditionally at the top of the method before
	 * any chance of failure) — a "burned" ID never appears in the output text, so its numeric
	 * slot must not shift every later visible ID's alias. Applied identically to both sides so
	 * this is purely a normalisation, not a loosening of the comparison.
	 */
	private static String realiasSequentialIds(String text)
	{
		Pattern idPattern = Pattern.compile("ID\\d+");
		Map<String, String> aliases = new LinkedHashMap<>();
		Matcher finder = idPattern.matcher(text);
		while (finder.find())
		{
			aliases.computeIfAbsent(finder.group(), k -> "ID" + String.format("%03d", aliases.size() + 1));
		}

		StringBuilder rewritten = new StringBuilder();
		Matcher replacer = idPattern.matcher(text);
		int last = 0;
		while (replacer.find())
		{
			rewritten.append(text, last, replacer.start());
			rewritten.append(aliases.get(replacer.group()));
			last = replacer.end();
		}
		rewritten.append(text.substring(last));
		return rewritten.toString();
	}

	private static PostProcessorSettings settingsFrom(JsonNode manifest)
	{
		List<NozzleSettings> nozzles = new ArrayList<>();
		for (JsonNode nozzleNode : manifest.get("nozzles"))
		{
			nozzles.add(new NozzleSettings(
					(float) nozzleNode.get("ejectionVolumeMm3").asDouble(),
					(float) nozzleNode.get("partialBMinimum").asDouble()));
		}

		return new PostProcessorSettings(
				manifest.get("numberOfPerimeters").asInt(),
				(float) manifest.get("perimeterExtrusionWidth_mm").asDouble(),
				manifest.get("firstLayerNozzle").asInt(),
				manifest.get("fillNozzle").asInt(),
				manifest.get("perimeterNozzle").asInt(),
				manifest.get("supportNozzle").asInt(),
				manifest.get("supportInterfaceNozzle").asInt(),
				manifest.get("infill_before_walls").asBoolean(),
				manifest.get("support_after_model").asBoolean(),
				manifest.path("magic_spiralize").asBoolean(false),
				(float) manifest.get("layerHeight_mm").asDouble(),
				manifest.get("maxClosesBeforeNozzleReselect").asInt(),
				nozzles,
				textOrEmpty(manifest.get("infillLayerThickness")),
				textOrEmpty(manifest.get("fillExtrusionWidth_mm")));
	}

	private static Optional<String> textOrEmpty(JsonNode node)
	{
		String text = node == null ? "" : node.asText();
		return text.isEmpty() ? Optional.empty() : Optional.of(text);
	}

	private static PostProcessorFeatureSet featureSetFrom(JsonNode manifest)
	{
		PostProcessorFeatureSet featureSet = new PostProcessorFeatureSet();
		for (JsonNode featureNode : manifest.get("enabledFeatures"))
		{
			featureSet.enableFeature(PostProcessorFeature.valueOf(featureNode.asText()));
		}
		return featureSet;
	}

	private static Supplier<String> sequentialIdGenerator()
	{
		AtomicInteger counter = new AtomicInteger();
		return () -> "ID" + String.format("%03d", counter.incrementAndGet());
	}

	private static List<String> extractMacroBody(String golden, String sectionLabel)
	{
		String startMarker = "; " + sectionLabel + "\n";
		String endMarker = "; End of " + sectionLabel + "\n";
		int start = golden.indexOf(startMarker) + startMarker.length();
		int end = golden.indexOf(endMarker, start);
		if (start < startMarker.length() || end < 0)
		{
			return List.of();
		}
		String body = golden.substring(start, end);
		String[] lines = body.split("\n", -1);
		return List.of(lines).subList(0, lines.length - 1);
	}

	private static String readClasspathText(String resourcePath) throws IOException
	{
		try (InputStream in = requireResource(resourcePath))
		{
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	private static InputStream requireResource(String resourcePath)
	{
		InputStream in = GoldenPipelineTest.class.getResourceAsStream(resourcePath);
		if (in == null)
		{
			throw new IllegalStateException("Missing golden fixture on classpath: " + resourcePath);
		}
		return in;
	}
}
