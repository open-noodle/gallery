package de.opennoodle.gallery.core.api

import kotlinx.coroutines.flow.StateFlow

/** [address] as it may be shown: without user name and password. */
data class KnownAddress(val id: Int, val address: String)

/**
 * Where the account's server is reached from where. On the Wi-Fi called [wifi] through [local], elsewhere
 * through the first of [external] that answers. [disclosed]: the user agreed to the app reading the name of the Wi-Fi.
 */
data class AddressSettings(
  val enabled: Boolean = false,
  val disclosed: Boolean = false,
  val wifi: String? = null,
  val local: KnownAddress? = null,
  val external: List<KnownAddress> = emptyList(),
)

/** What is known of a [KnownAddress], from here and now. */
sealed interface AddressCheck {
  data object Unchecked : AddressCheck

  data object Checking : AddressCheck

  /** This account's server answered there. */
  data object Works : AddressCheck

  data object Unreachable : AddressCheck

  data object Handshake : AddressCheck

  data object NotAServer : AddressCheck

  /** A server, and not this account's. */
  data object AnotherServer : AddressCheck

  /** A plain http address that was not used on this network before. Nothing is sent to it before the user checks it here. */
  data object NewNetwork : AddressCheck

  /** Only the user can say yes: [ServerAddresses.check] again, with this as its answer. */
  sealed interface Question : AddressCheck

  data class PlainHttp(val server: String) : Question

  data class Redirect(val from: String, val to: String) : Question
}

/**
 * The addresses of the account's server and the choice between them. Belongs to the session: signing out clears it, the server's
 * end of the session does not. An address is kept whether it answers now or not; nothing secret is sent to it before it did.
 */
interface ServerAddresses {
  val settings: StateFlow<AddressSettings>

  /** By [KnownAddress.id]; none is [AddressCheck.Unchecked]. Of this process. */
  val checks: StateFlow<Map<Int, AddressCheck>>

  /** What kept the local address out of reach may be gone: it is asked again, and the best one is looked for. */
  suspend fun lookAgain()

  /** Turning it on looks for the best address at once, if the user agreed. Off goes back to where the user signed in. */
  suspend fun setEnabled(on: Boolean)

  suspend fun disclose()

  suspend fun setWifi(name: String)

  /** What [text] is when it is saved, for showing. Null for what is no address. */
  fun addressOf(text: String): String?

  /** [address] as far as the system may keep it for a screen: no password, no query. */
  fun savable(address: String): String

  /** Whose headers these would be. */
  fun originOf(id: Int): String?

  /** Null removes it. The id of the address; null where [text] is none. */
  suspend fun setLocal(text: String?): Int?

  suspend fun addExternal(text: String): Int?

  /** An unchanged [text] keeps what is not shown of it. */
  suspend fun changeExternal(id: Int, text: String): Boolean

  suspend fun removeExternal(id: Int)

  suspend fun moveExternal(id: Int, to: Int)

  /** The user, here and now, wants the address used. [yes] answers the question that came of it before. */
  suspend fun check(id: Int, yes: AddressCheck.Question? = null)

  /** The Wi-Fi and the server in use now become [AddressSettings.wifi] and [AddressSettings.local]. False when the name of the Wi-Fi cannot be read. */
  suspend fun useCurrent(): Boolean
}

/** The name of the Wi-Fi this device is on. Null without one, or where Android does not say. */
fun interface WifiName {
  suspend fun read(): String?
}
