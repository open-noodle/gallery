package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** [kind] is what it draws; null for the eraser and Select. */
enum class MarkupTool(val kind: MarkupKind?) {
  Pen(MarkupKind.Pen), Highlighter(MarkupKind.Highlighter), Pencil(MarkupKind.Pencil), Eraser(null), Select(null)
}

/** A signature kept on this device: its lines as parts of its box, and how wide the box is for its height. */
@Serializable
data class Signature(val strokes: List<List<Double>>, val ratio: Double) {
  /** As it is stored. */
  val text: String get() = ApiCaller.json.encodeToString(serializer(), this)

  companion object {
    /** Null for what is none. */
    fun of(text: String): Signature? = try {
      ApiCaller.json.decodeFromString(serializer(), text)
    } catch (_: SerializationException) {
      null
    }

    /** Of what a finger drew; null when that is nothing. */
    fun drawn(lines: List<List<MarkupPoint>>): Signature? {
      if (lines.none { it.size > 1 }) return null
      val places = lines.flatten()
      val left = places.minOf { it.x }
      val top = places.minOf { it.y }
      val width = max(places.maxOf { it.x } - left, 1.0)
      val height = max(places.maxOf { it.y } - top, 1.0)
      fun part(value: Double) = webRound(value * 10_000) / 10_000
      // No more than the server takes.
      val kept = lines.filter { it.isNotEmpty() }.take(200).map { line ->
        line.fold(emptyList<Double>()) { all, p -> MarkupMark.extended(all, MarkupPoint(part((p.x - left) / width), part((p.y - top) / height))) }
      }
      // A flat line is no shape to pull at.
      return Signature(kept, (width / height).coerceIn(0.25, 12.0))
    }
  }
}

/**
 * What is drawn on a photo and the tool it is drawn with (`MarkupDraft.swift`, `markup-tools.svelte.ts` of the web). Places are in
 * the frame. Every change gives another one; the steps to go back to are the editor's ([EditHistory.drawn]), which has them already.
 */
data class MarkupDraft(
  /** The lowest first. */
  val marks: List<MarkupMark> = emptyList(),
  val tool: MarkupTool = MarkupTool.Pen,
  val isRuler: Boolean = false,
  val color: String = MarkupColor.Red.hex,
  /** Which mark is changed with Select. */
  val selection: Int? = null,
  val isSigning: Boolean = false,
  /** Something is still under a finger or being typed, and becomes one step once it is done. */
  val isOpen: Boolean = false,
  /** The Lenses tab is open: fingers only move lenses. */
  val isLenses: Boolean = false,
  /** The tool that comes back when it closes. */
  private val toolBefore: MarkupTool = MarkupTool.Pen,
  private val widths: Map<MarkupTool, Double> = mapOf(MarkupTool.Pen to 6.0, MarkupTool.Highlighter to 28.0, MarkupTool.Pencil to 4.0),
  private val opacities: Map<MarkupTool, Double> = mapOf(MarkupTool.Pen to 100.0, MarkupTool.Highlighter to 45.0, MarkupTool.Pencil to 90.0),
  private val stroke: Stroke? = null,
  private val move: Move? = null,
  /** The drawing when the finger went down. */
  private val before: List<MarkupMark>? = null,
) {
  data class Stroke(val start: MarkupPoint, val last: MarkupPoint, val path: List<MarkupPoint>, val isNeat: Boolean = false)

  data class Move(val start: MarkupPoint, val points: List<Double>, val width: Double, val handle: Int?)

  val selected: MarkupMark? get() = if (tool == MarkupTool.Select) selection?.let(marks::getOrNull) else null

  /** How many places the line under the finger has; it changes whenever the line grew, and is null once it can be no shape. */
  val growing: Int? get() = stroke?.takeIf { !it.isNeat && !isRuler }?.path?.size

  /** The editor went back or forward, or was reset: [marks] is what it shows now. */
  fun showing(marks: List<MarkupMark>): MarkupDraft =
    if (marks == this.marks) this else copy(marks = marks, selection = null, isOpen = false, stroke = null, move = null, before = null)

  // Tools

  fun choose(tool: MarkupTool): MarkupDraft =
    finishText().copy(tool = tool, selection = null, isSigning = false, isRuler = isRuler && tool.kind != null)

  fun toggleRuler(): MarkupDraft = (if (tool.kind == null) choose(MarkupTool.Pen) else this).let { it.copy(isRuler = !it.isRuler) }

  /** Of what is selected, or of the tool. */
  val shownColor: String get() = selected?.color ?: color
  val shownWidth: Double get() = selected?.width ?: widths[tool] ?: 0.0
  val shownOpacity: Double get() = selected?.opacity ?: opacities[tool] ?: 0.0

  fun setColor(color: String, isDone: Boolean = true): MarkupDraft = copy(color = color).change(isDone) { it.copy(color = color) }

  fun setWidth(width: Double, isDone: Boolean = true): MarkupDraft =
    if (tool.kind == null) change(isDone) { it.copy(width = width) } else copy(widths = widths + (tool to width))

  fun setOpacity(opacity: Double, isDone: Boolean = true): MarkupDraft =
    if (tool.kind == null) change(isDone) { it.copy(opacity = opacity) } else copy(opacities = opacities + (tool to opacity))

  fun setFont(font: MarkupFont): MarkupDraft = change(true) { it.copy(font = font) }

  fun setFilled(filled: Boolean): MarkupDraft = change(true) { it.copy(filled = filled) }

  /** A step only once the typing ends. */
  fun setText(text: String): MarkupDraft = change(false) { it.copy(text = text.take(MOST_LETTERS)) }

  /** Ends typing. A text without a word would be a mark nobody can see. */
  fun finishText(): MarkupDraft {
    if (isLenses) return copy(isOpen = false)
    val mark = selected ?: return this
    return if (mark.isSeen) copy(isOpen = false) else removeSelected()
  }

  private inline fun change(isDone: Boolean, body: (MarkupMark) -> MarkupMark): MarkupDraft {
    val mark = selected ?: return this
    return copy(marks = marks.toMutableList().also { it[selection!!] = body(mark) }, isOpen = !isDone)
  }

  fun removeSelected(): MarkupDraft {
    if (selected == null) return this
    return copy(marks = marks.filterIndexed { i, _ -> i != selection }, selection = null, isOpen = false)
  }

  /** Another signature takes the place of the selected one. */
  fun signAgain(): MarkupDraft = removeSelected().choose(MarkupTool.Select).copy(isSigning = true)

  fun stopSigning(): MarkupDraft = copy(isSigning = false)

  // Lenses

  /** Changes between drawing and moving lenses. */
  fun showLenses(isLenses: Boolean): MarkupDraft = when {
    isLenses == this.isLenses -> this
    isLenses -> choose(MarkupTool.Select).copy(isLenses = true, toolBefore = if (tool.kind == null) MarkupTool.Pen else tool)
    else -> choose(toolBefore).copy(isLenses = false)
  }

  val lenses: List<MarkupMark> get() = marks.filter { it.kind == MarkupKind.Lens }

  /**
   * One lens, on every face of the photo; null takes it away. Another one goes where the last one was, also when its eyes were moved.
   * Without a face it goes in the middle of [region], for people to pull onto the eyes.
   */
  fun choose(lens: LensId?, faces: List<List<Double>>, text: String, region: MarkupBox, canvas: MarkupCanvas): MarkupDraft {
    val calm = cancel()
    val now = calm.lenses
    val others = calm.marks.filter { it.kind != MarkupKind.Lens }
    val eyes = now.map { it.points }.ifEmpty { faces }.ifEmpty { listOf(middle(region, canvas.view)) }
    val added = if (lens == null) emptyList() else eyes.take((MOST_MARKS - others.size).coerceIn(0, MOST_LENSES)).map {
      MarkupMark(
        MarkupKind.Lens, it, MarkupColor.White.hex, width = 1.0, opacity = now.firstOrNull()?.opacity ?: 100.0,
        text = if (lens.lens.hasText) text.take(MOST_LENS_LETTERS) else null, lens = lens,
      )
    }
    // On a face it needs no pulling, and the dots would hide what it looks like.
    return calm.copy(marks = others + added, selection = if (added.isNotEmpty() && faces.isEmpty()) others.size else null, isOpen = false)
  }

  private fun middle(region: MarkupBox, view: MarkupView): List<Double> {
    val angle = -view.rotation * PI / 180
    // What is mirrored on screen has its left eye on the right.
    val reach = min(region.width, region.height) * 0.08 * if (view.mirrorsAcross == view.mirrorsDown) 1 else -1
    val x = region.x + region.width / 2
    val y = region.y + region.height / 2
    return ends(MarkupPoint(x - cos(angle) * reach, y - sin(angle) * reach), MarkupPoint(x + cos(angle) * reach, y + sin(angle) * reach), view)
  }

  fun setLensStrength(opacity: Double, isDone: Boolean = true): MarkupDraft = changeLenses(isDone) { it.copy(opacity = opacity) }

  /** A step only once the typing ends. */
  fun setLensText(text: String): MarkupDraft = changeLenses(false) { it.copy(text = text.take(MOST_LENS_LETTERS)) }

  private inline fun changeLenses(isDone: Boolean, body: (MarkupMark) -> MarkupMark): MarkupDraft =
    copy(marks = marks.map { if (it.kind == MarkupKind.Lens) body(it) else it }, isOpen = !isDone)

  // Adding

  /** A sticker is larger than words are. */
  fun add(sticker: String, region: MarkupBox, canvas: MarkupCanvas): MarkupDraft = add(MarkupKind.Text, region, canvas, sticker, part = 0.28)

  /** One that was uploaded, by its id. */
  fun addPicture(id: String, region: MarkupBox, canvas: MarkupCanvas): MarkupDraft = add(MarkupKind.Picture, region, canvas, part = 0.28, picture = id)

  /**
   * Puts something in the middle of [region], which is what the crop keeps of the frame. A signature needs one that was made. Letters
   * are [part] of its shorter side.
   */
  fun add(
    kind: MarkupKind, region: MarkupBox, canvas: MarkupCanvas, text: String = "", signature: Signature? = null, part: Double = 0.12, picture: String? = null,
  ): MarkupDraft {
    if (kind == MarkupKind.Signature && signature == null) return choose(MarkupTool.Select).copy(isSigning = true)
    // Lenses are chosen on their own tab.
    if (marks.size >= MOST_MARKS || kind == MarkupKind.Lens) return this
    val view = canvas.view
    val size = min(region.width, region.height)
    val x = region.x + region.width / 2
    val y = region.y + region.height / 2
    fun place(dx: Double, dy: Double) = view.toPhoto(MarkupPoint(x + dx, y + dy)).let { listOf(it.x, it.y) }
    fun box(width: Double, height: Double): List<Double> {
      val across = if (view.isSideways) height else width
      val down = if (view.isSideways) width else height
      return view.corners(MarkupBox(x - across / 2, y - down / 2, across, down))
    }
    val mark = when (kind) {
      MarkupKind.Text -> MarkupMark(
        kind, place(0.0, 0.0), color, width = webRound(size * part / view.unit).coerceIn(1.0, 1000.0), text = text, font = MarkupFont.Plain,
      )
      MarkupKind.Picture -> MarkupMark(kind, place(0.0, 0.0), color, width = webRound(size * part / view.unit).coerceIn(1.0, 1000.0), picture = picture)
      MarkupKind.Magnifier -> MarkupMark(kind, place(0.0, 0.0) + place(size * 0.2, 0.0), MarkupColor.White.hex)
      MarkupKind.Signature -> {
        val width = min(size * 0.6, size * 0.4 * signature!!.ratio)
        MarkupMark(kind, box(width, width / signature.ratio), color, width = 6.0, strokes = signature.strokes)
      }
      MarkupKind.Bubble -> MarkupMark(kind, box(size * 0.5, size * 0.36), color)
      MarkupKind.Box, MarkupKind.Oval, MarkupKind.Star -> MarkupMark(kind, box(size * 0.4, size * 0.4), color)
      else -> {
        // Up to the right on screen, however the photo is turned.
        val angle = (-45 - view.rotation) * PI / 180
        val dx = cos(angle) * size * 0.2
        val dy = sin(angle) * size * 0.2
        MarkupMark(kind, place(-dx, -dy) + place(dx, dy), color)
      }
    }
    // What was being typed may go, so this comes first.
    val rest = choose(MarkupTool.Select)
    return rest.copy(marks = rest.marks + mark, selection = rest.marks.size, isOpen = false)
  }

  // Fingers

  data class Handle(val index: Int, val place: MarkupPoint)

  /** Where the selected mark can be pulled into another shape. */
  fun handles(canvas: MarkupCanvas): List<Handle> {
    val mark = selected ?: return emptyList()
    val places = MarkupMark.places(mark.points)
    if (mark.kind.isSized) return canvas.box(mark).let { listOf(Handle(1, MarkupPoint(it.x + it.width, it.y + it.height))) }
    if (mark.kind.isFreehand || places.size != 2) return emptyList()
    return when (mark.kind) {
      MarkupKind.Arrow, MarkupKind.Line, MarkupKind.Lens -> places.mapIndexed { i, p -> Handle(i, canvas.view.toFrame(p)) }
      MarkupKind.Magnifier -> listOf(Handle(1, canvas.view.toFrame(places[1])))
      else -> canvas.box(mark).let { listOf(Handle(0, MarkupPoint(it.x, it.y)), Handle(1, MarkupPoint(it.x + it.width, it.y + it.height))) }
    }
  }

  /** [reach] is how near a handle has to be touched, [slack] how near a drawing. */
  fun press(p: MarkupPoint, slack: Double, reach: Double, canvas: MarkupCanvas): MarkupDraft {
    val calm = cancel().finishText()
    val held = calm.copy(before = calm.marks, isOpen = true)
    return when (tool) {
      MarkupTool.Eraser -> held.erased(p, slack, canvas)
      MarkupTool.Select -> {
        val handle = held.handles(canvas).firstOrNull { it.place.distance(p) < reach }?.index
        val now = if (handle == null) held.copy(selection = canvas.indexOf(held.marks, p, slack, isLenses)) else held
        now.selected?.let { now.copy(move = Move(p, it.points, it.width, handle)) } ?: now
      }
      else -> {
        if (calm.marks.size >= MOST_MARKS) return calm
        val place = canvas.view.toPhoto(p)
        val mark = MarkupMark(tool.kind!!, listOf(place.x, place.y), color, widths[tool] ?: 6.0, opacities[tool] ?: 100.0)
        held.copy(marks = held.marks + mark, stroke = Stroke(p, p, listOf(p)))
      }
    }
  }

  fun drag(p: MarkupPoint, slack: Double, canvas: MarkupCanvas): MarkupDraft = when {
    before == null -> this
    tool == MarkupTool.Eraser -> erased(p, slack, canvas)
    move != null -> moved(move, p, canvas)
    stroke != null && !stroke.isNeat -> drawn(stroke, p, canvas)
    else -> this
  }

  fun release(): MarkupDraft = if (before == null) this else copy(isOpen = false, stroke = null, move = null, before = null)

  /** What is being drawn or moved goes back: a second finger came down. */
  fun cancel(): MarkupDraft = if (before == null) this else copy(marks = before, isOpen = false, stroke = null, move = null, before = null)

  /** Moves the selected mark by so much, as the screen shows it. */
  fun nudge(right: Double, down: Double, canvas: MarkupCanvas): MarkupDraft {
    val angle = -canvas.view.rotation * PI / 180
    val dx = cos(angle) * right - sin(angle) * down
    val dy = sin(angle) * right + cos(angle) * down
    return change(true) { it.copy(points = shifted(it.points, dx, dy, canvas.view)) }
  }

  /** A line becomes the shape it looks like; the same again when it looks like none. */
  fun neatened(canvas: MarkupCanvas): MarkupDraft {
    if (stroke == null || stroke.isNeat || isRuler) return this
    val shape = NeatShape.of(stroke.path) ?: return this
    val kind = tool.kind ?: return this
    // A highlighter only gets straight: a box or an arrow would not be drawn with one.
    if (kind == MarkupKind.Highlighter && shape.kind != MarkupKind.Line) return this
    val (_, from, to) = shape
    val points = if (shape.kind.isLine) ends(from, to, canvas.view) else canvas.view.corners(MarkupBox(from.x, from.y, to.x - from.x, to.y - from.y))
    // A straight line of a pen, highlighter or pencil still looks like one.
    return last { it.copy(kind = if (shape.kind == MarkupKind.Line) kind else shape.kind, points = points) }.copy(stroke = stroke.copy(isNeat = true))
  }

  private inline fun last(change: (MarkupMark) -> MarkupMark) = copy(marks = marks.dropLast(1) + change(marks.last()))

  private fun erased(p: MarkupPoint, slack: Double, canvas: MarkupCanvas): MarkupDraft {
    val index = canvas.indexOf(marks, p, slack) ?: return this
    return copy(marks = marks.filterIndexed { i, _ -> i != index })
  }

  private fun moved(move: Move, p: MarkupPoint, canvas: MarkupCanvas): MarkupDraft {
    val mark = selected?.copy(points = move.points) ?: return this
    val view = canvas.view
    if (mark.kind.isSized && move.handle != null) {
      // It grows around its middle, as far as its corner is pulled.
      val b = canvas.box(mark.copy(width = move.width))
      val pulled = 2 * hypot(p.x - b.x - b.width / 2, p.y - b.y - b.height / 2) / max(hypot(b.width, b.height), 1e-6)
      return change(false) { it.copy(width = webRound(move.width * pulled).coerceIn(MarkupMark.TEXT_SIZES)) }
    }
    val points = when {
      move.handle == null -> shifted(move.points, p.x - move.start.x, p.y - move.start.y, view)
      mark.kind == MarkupKind.Arrow || mark.kind == MarkupKind.Line || mark.kind == MarkupKind.Magnifier || mark.kind == MarkupKind.Lens -> {
        val place = view.toPhoto(p)
        move.points.toMutableList().also {
          it[move.handle * 2] = place.x
          it[move.handle * 2 + 1] = place.y
        }
      }
      else -> {
        val b = canvas.box(mark)
        // The other corner stays where it is.
        val isFirst = move.handle == 0
        val fixedX = if (isFirst) b.x + b.width else b.x
        val fixedY = if (isFirst) b.y + b.height else b.y
        val x = if (isFirst) min(p.x, fixedX - LEAST) else max(p.x, fixedX + LEAST)
        val y = if (isFirst) min(p.y, fixedY - LEAST) else max(p.y, fixedY + LEAST)
        view.corners(MarkupBox(min(x, fixedX), min(y, fixedY), abs(x - fixedX), abs(y - fixedY)))
      }
    }
    return change(false) { it.copy(points = points) }
  }

  private fun drawn(stroke: Stroke, p: MarkupPoint, canvas: MarkupCanvas): MarkupDraft {
    val view = canvas.view
    val start = stroke.start
    if (isRuler) {
      val angle = webRound(atan2(p.y - start.y, p.x - start.x) / RULER_STEP) * RULER_STEP
      val length = start.distance(p)
      return last { it.copy(points = ends(start, MarkupPoint(start.x + cos(angle) * length, start.y + sin(angle) * length), view)) }
    }
    if (p.distance(stroke.last) <= 2) return this
    return last { it.copy(points = MarkupMark.extended(it.points, view.toPhoto(p))) }.copy(stroke = stroke.copy(last = p, path = stroke.path + p))
  }

  private fun ends(from: MarkupPoint, to: MarkupPoint, view: MarkupView): List<Double> {
    val a = view.toPhoto(from)
    val b = view.toPhoto(to)
    return listOf(a.x, a.y, b.x, b.y)
  }

  private fun shifted(points: List<Double>, dx: Double, dy: Double, view: MarkupView): List<Double> {
    val from = view.toPhoto(MarkupPoint(0.0, 0.0))
    val to = view.toPhoto(MarkupPoint(dx, dy))
    return points.mapIndexed { i, value -> (value + if (i % 2 == 0) to.x - from.x else to.y - from.y).coerceIn(MarkupView.FURTHEST) }
  }

  companion object {
    /** What Add puts in the middle of the photo. */
    val ADDED = listOf(
      MarkupKind.Text, MarkupKind.Arrow, MarkupKind.Line, MarkupKind.Box, MarkupKind.Oval, MarkupKind.Star, MarkupKind.Bubble, MarkupKind.Magnifier,
      MarkupKind.Signature,
    )

    /** The most the server takes. */
    private const val MOST_MARKS = 1000
    private const val MOST_LENSES = 20
    private const val MOST_LETTERS = 500
    private const val MOST_LENS_LETTERS = 40

    /** A shape is not pulled smaller than this. */
    private const val LEAST = 4.0

    /** The ruler turns a line in steps of 15 degrees. */
    private const val RULER_STEP = PI / 12
  }
}
