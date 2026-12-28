package de.opennoodle.gallery.app

import androidx.work.Configuration
import de.opennoodle.gallery.core.media.mediaPermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** What a user's data depends on and no screen would show. */
class ManifestTest {
  private fun xml(path: String): Element =
    DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main", path)).documentElement

  private fun NodeList.elements() = (0 until length).mapNotNull { item(it) as? Element }

  private val application = xml("AndroidManifest.xml").getElementsByTagName("application").elements().single()

  @Test
  fun `nothing is backed up or transferred`() {
    assertEquals("false", application.getAttribute("android:allowBackup"))
    assertEquals("false", application.getAttribute("android:fullBackupContent"))
    assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
    val sections = xml("res/xml/data_extraction_rules.xml").childNodes.elements()
    assertEquals(listOf("cloud-backup", "device-transfer", "cross-platform-transfer"), sections.map { it.tagName })
    for (section in sections) {
      val rules = section.childNodes.elements()
      assertTrue(rules.all { it.tagName == "exclude" && it.getAttribute("path") == "." })
      assertEquals(
        setOf("root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref"),
        rules.map { it.getAttribute("domain") }.toSet(),
      )
    }
  }

  @Test
  fun `locked photos are handed out by a provider of their own, from a folder of their own`() {
    val provider = application.getElementsByTagName("provider").elements().single { it.getAttribute("android:name") == ".platform.LockedShareProvider" }
    assertEquals("false", provider.getAttribute("android:exported"))
    fun paths(file: String) = xml("res/xml/$file").childNodes.elements().map { it.tagName to it.getAttribute("path") }
    assertEquals(listOf("cache-path" to "outgoing-locked/"), paths("locked_files.xml"))
    assertTrue("the other one, which any preview may ask, has nothing of them", paths("shared_files.xml").none { "outgoing-locked/".startsWith(it.second) })
  }

  /** A shell may profile and dump the heap of a profileable app: only the builds that benchmarks measure are. */
  @Test
  fun `what ships cannot be profiled from a shell, what benchmarks measure can`() {
    assertTrue("src/main", application.getElementsByTagName("profileable").length == 0)
    for (type in listOf("benchmarkRelease", "nonMinifiedRelease")) {
      val manifest = File("src/$type/AndroidManifest.xml")
      assertTrue("$type has a manifest", manifest.exists())
      val profileable = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest).documentElement.getElementsByTagName("profileable").elements().single()
      assertEquals(type, "true", profileable.getAttribute("android:shell"))
    }
  }

  @Test
  fun `plain http and user certificates are allowed`() {
    assertEquals("@xml/network_security_config", application.getAttribute("android:networkSecurityConfig"))
    val config = xml("res/xml/network_security_config.xml")
    assertEquals("true", config.getElementsByTagName("base-config").elements().single().getAttribute("cleartextTrafficPermitted"))
    assertEquals(listOf("system", "user"), config.getElementsByTagName("certificates").elements().map { it.getAttribute("src") })
  }

  @Test
  fun `back is predictive, languages are listed, right to left is on`() {
    assertEquals("true", application.getAttribute("android:enableOnBackInvokedCallback"))
    assertEquals("@xml/locales_config", application.getAttribute("android:localeConfig"))
    assertEquals("true", application.getAttribute("android:supportsRtl"))
  }

  private fun filtersOf(component: Element) = component.getElementsByTagName("intent-filter").elements()
  private fun Element.data(attribute: String) = getElementsByTagName("data").elements().map { it.getAttribute("android:$attribute") }.filter { it.isNotEmpty() }
  private fun Element.actions() = getElementsByTagName("action").elements().map { it.getAttribute("android:name").substringAfterLast('.') }

  @Test
  fun `links are claimed only by an alias that is off until nobody else answers them, and the sign-in callback only while it waits`() {
    val components = listOf("activity", "activity-alias").flatMap { application.getElementsByTagName(it).elements() }
    val schemes = components.associate { it.getAttribute("android:name") to filtersOf(it).flatMap { f -> f.data("scheme") }.toSet() }
    assertEquals(
      mapOf(".MainActivity" to setOf("content"), ".OAuthCallbackActivity" to setOf("app.immich"), ".Links" to setOf("immich", "noodle-gallery", "https")),
      schemes.filterValues { it.isNotEmpty() },
    )
    for (name in listOf(".OAuthCallbackActivity", ".Links")) assertEquals(name, "false", components.single { it.getAttribute("android:name") == name }.getAttribute("android:enabled"))
    val links = components.single { it.getAttribute("android:name") == ".Links" }
    assertEquals(".MainActivity", links.getAttribute("android:targetActivity"))
    val web = filtersOf(links).single { "https" in it.data("scheme") }
    assertEquals("the hosts DeepLinkParser reads, and no other", de.opennoodle.gallery.core.model.DeepLinkParser.webHosts, web.data("host").toSet())
    assertEquals(listOf("https"), web.data("scheme"))
  }

  @Test
  fun `of other apps only photos and videos are taken, to upload or to show, and never by a path`() {
    val main = application.getElementsByTagName("activity").elements().single { it.getAttribute("android:name") == ".MainActivity" }
    val taking = filtersOf(main).filter { "MAIN" !in it.actions() }
    assertEquals(listOf(listOf("SEND", "SEND_MULTIPLE"), listOf("VIEW")), taking.map { it.actions() })
    for (filter in taking) assertEquals(listOf("image/*", "video/*"), filter.data("mimeType"))
    assertEquals(listOf(emptyList(), listOf("content")), taking.map { it.data("scheme") })
    assertEquals(listOf("@string/intent_upload_to_app", "@string/intent_view_in_app"), taking.map { it.getAttribute("android:label") })
  }

  @Test
  fun `the permissions for photos are those that are asked for, with the old one only where there is no other`() {
    val declared = xml("AndroidManifest.xml").getElementsByTagName("uses-permission").elements()
      .associate { it.getAttribute("android:name") to it.getAttribute("android:maxSdkVersion") }
    for (sdk in 30..37) for (permission in mediaPermissions(sdk)) assertTrue("$permission on $sdk", declared[permission]?.let { it.isEmpty() || it.toInt() >= sdk } == true)
    assertEquals("32", declared["android.permission.READ_EXTERNAL_STORAGE"])
    // Nothing is written; media management is device trash mirroring's alone, asked from its setting, and only from Android 12.
    assertEquals(listOf("android.permission.MANAGE_MEDIA"), declared.keys.filter { "WRITE" in it || "MANAGE" in it })
    assertEquals("", declared["android.permission.MANAGE_MEDIA"])
  }

  @Test
  fun `the precise location is only for the name of the Wi-Fi, and nothing is done in its name`() {
    val declared = xml("AndroidManifest.xml").getElementsByTagName("uses-permission").elements().map { it.getAttribute("android:name").substringAfterLast('.') }
    assertTrue(declared.containsAll(listOf("ACCESS_WIFI_STATE", "ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION", "ACCESS_BACKGROUND_LOCATION")))
    assertEquals(emptyList<String>(), declared.filter { it == "NEARBY_WIFI_DEVICES" || it == "FOREGROUND_SERVICE_LOCATION" || it == "CHANGE_WIFI_STATE" })
  }

  @Test
  fun `WorkManager is made when a widget wants it, not at every start`() {
    val startup = application.getElementsByTagName("meta-data").elements().single { it.getAttribute("android:name") == "androidx.work.WorkManagerInitializer" }
    assertEquals("remove", startup.getAttribute("tools:node"))
    assertTrue(Configuration.Provider::class.java.isAssignableFrom(GalleryApp::class.java))
  }

  @Test
  fun `other apps get only what is handed to them`() {
    val providers = application.getElementsByTagName("provider").elements()
    assertEquals(
      listOf("androidx.startup.InitializationProvider", "androidx.core.content.FileProvider", ".platform.LockedShareProvider"), providers.map { it.getAttribute("android:name") },
    )
    for (provider in providers) assertEquals("false", provider.getAttribute("android:exported"))
    val paths = xml("res/xml/shared_files.xml").childNodes.elements()
    assertEquals(listOf("cache-path" to "shared/", "cache-path" to "outgoing/"), paths.map { it.tagName to it.getAttribute("path") })
  }

  private fun permissions() = xml("AndroidManifest.xml").getElementsByTagName("uses-permission").elements()
    .associate { it.getAttribute("android:name").removePrefix("android.permission.") to it.getAttribute("android:maxSdkVersion") }

  @Test
  fun `backup has no service in the foreground where there are transfer jobs, and the camera bubble is the one declared at Play`() {
    val declared = permissions()
    // The bubble's service runs on every version; backup's only before transfer jobs.
    assertEquals("", declared["FOREGROUND_SERVICE"])
    assertEquals(listOf("FOREGROUND_SERVICE_SPECIAL_USE"), declared.keys.filter { it.startsWith("FOREGROUND_SERVICE_") })
    val services = application.getElementsByTagName("service").elements().filter { it.getAttribute("android:foregroundServiceType").isNotEmpty() }
    val backup = services.single { it.getAttribute("android:foregroundServiceType") == "dataSync" }
    assertEquals("@bool/backup_service", backup.getAttribute("android:enabled"))
    assertEquals(listOf("true", "false"), listOf("values", "values-v34").map { xml("res/$it/background.xml").getElementsByTagName("bool").elements().single().textContent })
    val bubble = services.single { it.getAttribute("android:foregroundServiceType") == "specialUse" }
    assertEquals(".bubble.CameraBubbleService", bubble.getAttribute("android:name"))
    // Play asks why; the answer is in the manifest.
    val property = bubble.getElementsByTagName("property").elements().single()
    assertEquals("android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE", property.getAttribute("android:name"))
    assertEquals(2, services.size)
  }

  @Test
  fun `background backup has the permissions it needs and no exact alarm, no wake lock, no exemption from the battery's rules`() {
    val declared = permissions().keys
    assertTrue(declared.containsAll(listOf("RECEIVE_BOOT_COMPLETED", "RUN_USER_INITIATED_JOBS", "POST_NOTIFICATIONS", "ACCESS_LOCAL_NETWORK")))
    assertEquals(emptyList<String>(), declared.filter { it in setOf("WAKE_LOCK", "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM", "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS") })
  }

  @Test
  fun `one process has the one uploader, and only Android reaches what runs without a screen`() {
    for (tag in listOf("activity", "service", "receiver", "provider")) for (component in application.getElementsByTagName(tag).elements()) {
      assertEquals(component.getAttribute("android:name"), "", component.getAttribute("android:process"))
      if (tag == "service" || tag == "receiver") assertEquals("false", component.getAttribute("android:exported"))
    }
    val job = application.getElementsByTagName("service").elements().single { "JobService" in it.getAttribute("android:name") }
    assertEquals("android.permission.BIND_JOB_SERVICE", job.getAttribute("android:permission"))
    val receivers = application.getElementsByTagName("receiver").elements()
    assertEquals(setOf(".background.BackupReceiver", ".background.TaskReceiver"), receivers.map { it.getAttribute("android:name") }.toSet())
    // A download's cancel button reaches it by name, and nothing else does.
    assertEquals(0, receivers.single { "TaskReceiver" in it.getAttribute("android:name") }.getElementsByTagName("intent-filter").length)
    val receiver = receivers.single { "BackupReceiver" in it.getAttribute("android:name") }
    assertEquals(
      setOf("BOOT_COMPLETED", "MY_PACKAGE_REPLACED", "TIME_SET", "TIMEZONE_CHANGED"),
      receiver.getElementsByTagName("action").elements().map { it.getAttribute("android:name").substringAfterLast('.') }.toSet(),
    )
  }
}
