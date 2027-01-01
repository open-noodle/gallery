package de.opennoodle.gallery.bench

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.TraceMetric
import androidx.benchmark.traceprocessor.TraceProcessor

/**
 * The frames that reached the screen late or never, as Android's own frame timeline has them. FrameTimingMetric's `frameOverrunMs`
 * cannot say it: a frame drawn one ahead in the queue is over its deadline there and still on time on the screen, which on a tablet at
 * 120 Hz were 99 % of a smooth fling.
 */
@OptIn(ExperimentalMetricApi::class)
class LateFrames : TraceMetric() {
  override fun getMeasurements(captureInfo: CaptureInfo, traceSession: TraceProcessor.Session): List<Measurement> {
    val row = traceSession.query(
      """
      SELECT count(*) AS frames,
        ifnull(sum(present_type IN ('Late Present', 'Dropped Frame')), 0) AS late,
        ifnull(max(CASE WHEN present_type IN ('Late Present', 'Dropped Frame') THEN dur END), 0) AS worst
      FROM actual_frame_timeline_slice JOIN process USING (upid)
      WHERE process.name = '${captureInfo.targetPackageName}' AND present_type != 'Unspecified Present'
      """.trimIndent(),
    ).single()
    val frames = row.long("frames")
    check(frames > 0) { "no frames were drawn" }
    return listOf(
      Measurement("lateFramesPercent", 100.0 * row.long("late") / frames),
      Measurement("latestFrameMs", row.long("worst") / 1e6),
    )
  }
}
