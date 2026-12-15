package org.rbxslicer.postprocessor.output;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.DecimalFormat;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import org.rbxslicer.postprocessor.IGCodeSink;
import org.rbxslicer.postprocessor.IMacroSource;
import org.rbxslicer.postprocessor.settings.PostProcessorSettings;

/**
 * Writes the pre-print header: banner, post-processed-on timestamp, a settings echo block, and
 * the {@code before_print} macro wrapped in the {@code "; Pre print gcode"}/
 * {@code "; End of Pre print gcode"} sentinel comments. The closing sentinel is load-bearing —
 * the legacy {@code GCodeValidator} scans for it to know where to start validating
 * ({@code GCodeValidator.java:93}). Ported from the legacy
 * {@code OutputUtilities.prependPrePrintHeader}.
 *
 * <p><b>{@code useNozzle0}/{@code useNozzle1} are misleadingly named in legacy — they are really
 * "nozzle heat required," not "nozzle in use."</b> Legacy hardcodes both {@code false} for every
 * head except {@code DUAL_MATERIAL_HEAD} (`PostProcessor.java:378-379`); only for DM heads are
 * they derived from {@code TimeAndVolumeCalcResult} (M4) — {@code
 * extruderEStats/DStats.getVolume() > 0}. For every rung this module's golden harness covers so
 * far (single-material heads), both are simply {@code false}, which is why the golden header has
 * no nozzle-ejection-volume echo line at all — confirmed against real captured output, not
 * assumed.</p>
 */
public class HeaderWriter
{
	private static final DateTimeFormatter TIMESTAMP_FORMAT =
			DateTimeFormatter.ofPattern("EEE d MMM y HH:mm:ss", Locale.UK);
	private static final DecimalFormat NOZZLE_VOLUME_FORMAT = new DecimalFormat("#.####");

	private final IMacroSource macroSource;
	private final Supplier<ZonedDateTime> clock;

	public HeaderWriter(IMacroSource macroSource)
	{
		this(macroSource, () -> ZonedDateTime.now(Clock.systemDefaultZone()));
	}

	/** Test seam for deterministic timestamps. */
	HeaderWriter(IMacroSource macroSource, Supplier<ZonedDateTime> clock)
	{
		this.macroSource = macroSource;
		this.clock = clock;
	}

	public void prependPrePrintHeader(
			IGCodeSink writer,
			String headTypeCode,
			PostProcessorSettings settings,
			boolean useNozzle0,
			boolean useNozzle1,
			boolean requireSafetyFeatures)
	{
		try
		{
			writer.writeOutput(";###############################################################################\n");
			writer.writeOutput("; Roboxised by the rbxslicer post processor on "
					+ TIMESTAMP_FORMAT.format(clock.get()) + "\n");
			writer.writeOutput("; " + "\n");

			writer.writeOutput(";\n; Settings\n");
			writeDisplaySetting(writer, "infillLayerThickness", settings.infillLayerThicknessDisplay());
			writeDisplaySetting(writer, "fillExtrusionWidth_mm", settings.fillExtrusionWidthMmDisplay());

			List<org.rbxslicer.postprocessor.settings.NozzleSettings> nozzles = settings.nozzles();
			if (!nozzles.isEmpty() && useNozzle0)
			{
				writeFloatSetting(writer, "nozzle0_ejectionvolume", nozzles.get(0).ejectionVolumeMm3());
			}
			if (nozzles.size() > 1 && useNozzle1)
			{
				writeFloatSetting(writer, "nozzle1_ejectionvolume", nozzles.get(1).ejectionVolumeMm3());
			}

			writer.writeOutput(";\n; Pre print gcode\n");
			for (String macroLine : macroSource.macroLines(
					"before_print", headTypeCode, useNozzle0, useNozzle1, requireSafetyFeatures))
			{
				writer.writeOutput(macroLine);
				writer.newLine();
			}
			writer.writeOutput("; End of Pre print gcode\n");
		}
		catch (IOException ex)
		{
			throw new UncheckedIOException("Failed to add pre-print header in post processor", ex);
		}
	}

	private void writeDisplaySetting(IGCodeSink writer, String valueId, java.util.Optional<String> value)
			throws IOException
	{
		if (value.isPresent() && !value.get().trim().isEmpty())
		{
			writer.writeOutput(";# " + valueId + " = " + value.get().trim() + "\n");
		}
	}

	private void writeFloatSetting(IGCodeSink writer, String valueId, float value) throws IOException
	{
		if (value > 0.0f)
		{
			writer.writeOutput(";# " + valueId + " = " + NOZZLE_VOLUME_FORMAT.format(value) + "\n");
		}
	}
}
