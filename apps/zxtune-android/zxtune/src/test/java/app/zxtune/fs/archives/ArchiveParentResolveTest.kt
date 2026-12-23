package app.zxtune.fs.archives

import android.net.Uri
import app.zxtune.MainApplication
import app.zxtune.core.Identifier
import app.zxtune.fs.Vfs
import app.zxtune.fs.VfsArchive
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class ArchiveParentResolveTest {
    @Test
    fun `indexed child with missing parent is not the end of the resolve chain`() {
        val context = RuntimeEnvironment.getApplication()
        MainApplication.initialize(context)
        val id = Identifier(Uri.parse("test:/archive.zip"), "missing-parent/child")
        val holder = Class.forName("${VfsArchive::class.java.name}\$Holder")
        val archive = ReflectionHelpers.getStaticField<VfsArchive>(holder, "INSTANCE")
        val service = ReflectionHelpers.getField<ArchivesService>(archive, "service")
        val db = ReflectionHelpers.getField<Database>(service, "db")
        db.addDirEntry(DirEntry.create(id))

        val child = requireNotNull(VfsArchive.resolve(id.fullLocation))
        assertNull(child.parent)
        assertThrows(Vfs.Unresolved::class.java) { VfsArchive.resolveParent(child) }

        db.addDirEntry(DirEntry.create(Identifier(id.dataLocation, "missing-parent")))
        assertNotNull(VfsArchive.resolveParent(child))
    }
}
