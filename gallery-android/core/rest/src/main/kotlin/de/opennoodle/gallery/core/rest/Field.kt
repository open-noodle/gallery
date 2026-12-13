package de.opennoodle.gallery.core.rest

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** A JSON field that may be left out or null, which mean different things ("leave it" and "clear it" in an update). */
@Serializable(with = FieldSerializer::class)
sealed interface Field<out T> {
  /** Not in the JSON at all. Never written. */
  data object Absent : Field<Nothing>

  data class Present<out T>(val value: T?) : Field<T>

  val valueOrNull: T? get() = (this as? Present)?.value

  companion object {
    val Null: Field<Nothing> = Present(null)
  }
}

@OptIn(ExperimentalSerializationApi::class)
internal class FieldSerializer<T>(private val value: KSerializer<T>) : KSerializer<Field<T>> {
  override val descriptor: SerialDescriptor = SerialDescriptor("de.opennoodle.gallery.Field", value.descriptor).nullable

  override fun serialize(encoder: Encoder, value: Field<T>) {
    val content = value.valueOrNull
    if (content == null) encoder.encodeNull() else encoder.encodeSerializableValue(this.value, content)
  }

  override fun deserialize(decoder: Decoder): Field<T> = Field.Present(
    if (decoder.decodeNotNullMark()) decoder.decodeSerializableValue(value) else decoder.decodeNull(),
  )
}
