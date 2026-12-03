package de.opennoodle.gallery.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** mobile/lib/services/folder.service.dart, `getFolderStructure` and `getFolderAssets`. */
class FoldersTest {
  private fun names(folder: Folder) = folder.children.map { it.name }

  @Test
  fun `paths become a tree of their parts, and a folder of photos may also hold folders`() {
    val root = folderTree(listOf("/data/upload/a/16", "/data/upload/a/16/b7", "/data/upload/b"), FolderOrder.Ascending)
    assertTrue(root.isRoot)
    assertEquals(listOf("data"), names(root))
    val upload = root.find("data/upload")!!
    assertEquals("upload", upload.name)
    assertEquals(listOf("a", "b"), names(upload))
    val sixteen = root.find("data/upload/a/16")!!
    assertTrue("its own photos are listed", sixteen.hasPhotos)
    assertEquals(listOf("b7"), names(sixteen))
    assertFalse("only the parts between have none", upload.hasPhotos)
  }

  @Test
  fun `a path with or without its slashes, and with doubled ones, is the same folder`() {
    val root = folderTree(listOf("upload/x", "/upload/x/", "//upload//y", "/", ""), FolderOrder.Ascending)
    assertEquals(listOf("upload"), names(root))
    assertEquals(listOf("x", "y"), names(root.find("/upload/")!!))
    assertTrue(root.find("upload/x")!!.hasPhotos)
    assertFalse("the root itself is not a folder of the list", root.hasPhotos)
  }

  @Test
  fun `names are in order on every level, either way, with the case of a letter mattering last`() {
    val paths = listOf("/b/z", "/B/a", "/a/y", "/a/Y", "/c/2", "/c/10")
    val up = folderTree(paths, FolderOrder.Ascending)
    assertEquals(listOf("a", "b", "B", "c"), names(up))
    assertEquals(listOf("y", "Y"), names(up.find("a")!!))
    assertEquals("numbers by their value", listOf("2", "10"), names(up.find("c")!!))
    val down = folderTree(paths, FolderOrder.Descending)
    assertEquals(listOf("c", "B", "b", "a"), names(down))
    assertEquals(listOf("Y", "y"), names(down.find("a")!!))
    assertEquals(listOf("10", "2"), names(down.find("c")!!))
  }

  @Test
  fun `a folder knows how many it holds and the way to it`() {
    val root = folderTree(listOf("/p/q/r", "/p/q/s", "/p/t"), FolderOrder.Ascending)
    assertEquals(2, root.find("p")!!.children.size)
    assertEquals(listOf("p" to "p", "q" to "p/q", "r" to "p/q/r"), root.find("p/q/r")!!.crumbs.map { it.name to it.path })
    assertEquals(emptyList<Folder>(), root.crumbs)
    assertNull("a folder that is gone is not found", root.find("p/x"))
    assertEquals(root, root.find(""))
  }

  @Test
  fun `the server is asked for a folder without its leading slash, and for the root with one`() {
    val root = folderTree(listOf("/data/upload"), FolderOrder.Ascending)
    assertEquals("data/upload", root.find("data/upload")!!.serverPath)
    assertEquals("/", root.serverPath)
  }

  @Test
  fun `nothing listed is an empty root`() {
    val root = folderTree(emptyList(), FolderOrder.Descending)
    assertEquals(emptyList<Folder>(), root.children)
    assertFalse(root.hasPhotos)
  }
}
