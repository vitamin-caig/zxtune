package app.zxtune.fs.provider

import android.net.Uri
import android.os.OperationCanceledException
import app.zxtune.fs.TestDir
import app.zxtune.fs.TestFile
import app.zxtune.fs.VfsObject
import app.zxtune.utils.ProgressCallback
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.reset
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ResolveOperationTest {

    private val URI1 = mock<Uri>()
    private val resolver = mock<Resolver>()
    private val schema = mock<SchemaSource>()
    private val callback = mock<AsyncQueryOperation.Callback>()
    private val file = object : TestFile(1, "unused") {
        override val parent: VfsObject? = null
    }
    private val fileObject = Schema.Content.File(
        file.uri,
        file.name,
        file.description,
        null,
        file.size,
        Schema.Content.File.Type.UNKNOWN
    )
    private val dir = TestDir(2)
    private val dirObject = Schema.Content.Dir(dir.uri, dir.name, dir.description, null, false)

    @Before
    fun setUp() = reset(resolver, schema, callback)

    @After
    fun tearDown() = verifyNoMoreInteractions(resolver, schema, callback)

    @Test
    fun `not resolved`() {
        with(ResolveOperation(URI1, resolver, schema, callback)) {
            call().use {
                assertEquals(0, it.count)
                assertEquals(Schema.Content.COLUMNS.toList(), it.columnNames.toList())
            }
            status().run {
                assertEquals(1, count)
                moveToFirst()
                assertEquals(
                    Schema.Status.Progress.createIntermediate(),
                    Schema.Object.parse(this) as Schema.Status.Progress
                )
            }
        }
        verify(resolver).resolve(eq(URI1), any())
    }

    @Test
    fun `resolver miss returns empty content without a second cancellation check`() {
        resolver.stub {
            on { resolve(any(), any()) } doAnswer {
                try {
                    it.getArgument<ProgressCallback>(1).onProgressUpdate(1, 2)
                } catch (_: OperationCanceledException) {
                }
                Result.success(null)
            }
        }
        callback.stub {
            on { checkForCancel() } doAnswer { throw OperationCanceledException("Canceled") }
        }
        ResolveOperation(URI1, resolver, schema, callback).call().use {
            assertEquals(0, it.count)
        }
        verify(resolver).resolve(eq(URI1), any())
        verify(callback).checkForCancel()
    }

    @Test
    fun `cancel during target conversion rejects resolve`() {
        var canceled = false
        resolver.stub { on { resolve(any(), any()) } doReturn Result.success(file) }
        schema.stub {
            on { resolved(file) } doAnswer {
                canceled = true
                fileObject
            }
        }
        callback.stub {
            on { checkForCancel() } doAnswer {
                if (canceled) throw OperationCanceledException("Canceled")
            }
        }
        assertThrows(OperationCanceledException::class.java) {
            ResolveOperation(URI1, resolver, schema, callback).call().close()
        }
        verify(resolver).resolve(eq(URI1), any())
        verify(schema).resolved(file)
        verify(callback, times(2)).checkForCancel()
    }

    @Test
    fun `resolve file no progress`() {
        resolver.stub {
            on { resolve(any(), any()) } doReturn Result.success(file)
        }
        schema.stub {
            on { resolved(file) } doReturn fileObject
        }
        with(ResolveOperation(file.uri, resolver, schema, callback)) {
            requireNotNull(call()).run {
                assertEquals(1, count)
                moveToFirst()
                assertEquals(fileObject, Schema.Object.parse(this) as Schema.Content.File)
            }
            status().run {
                assertEquals(1, count)
                moveToFirst()
                assertEquals(
                    Schema.Status.Progress.createIntermediate(),
                    Schema.Object.parse(this) as Schema.Status.Progress
                )
            }
        }
        verify(resolver).resolve(eq(file.uri), any())
        verify(callback, times(3)).checkForCancel()
        verify(schema).resolved(file)
    }

    @Test
    fun `cancel triggered by fake parent stops parent chain`() {
        val grandParent = object : TestDir(5) {
            override val parent: VfsObject? = null
        }
        var parentTraversed = false
        val parentDir = object : TestDir(3) {
            override val parent: VfsObject?
                get() {
                    parentTraversed = true
                    return grandParent
                }
        }
        var canceled = false
        val leaf = object : TestDir(4) {
            override val parent: VfsObject?
                get() {
                    canceled = true
                    return parentDir
                }
        }
        resolver.stub {
            on { resolve(any(), any()) } doReturn Result.success(leaf)
        }
        callback.stub {
            on { checkForCancel() } doAnswer {
                if (canceled) throw OperationCanceledException("Canceled")
            }
        }
        schema.stub {
            on { resolved(any()) } doAnswer {
                val obj = it.getArgument<VfsObject>(0)
                Schema.Content.Dir(obj.uri, obj.name, obj.description, null, false)
            }
        }
        assertThrows(OperationCanceledException::class.java) {
            ResolveOperation(leaf.uri, resolver, schema, callback).call()
        }
        verify(resolver).resolve(eq(leaf.uri), any())
        verify(callback, atLeast(1)).checkForCancel()
        verify(schema).resolved(leaf)
        verify(schema, never()).resolved(parentDir)
        verify(schema, never()).resolved(grandParent)
        assertFalse(parentTraversed)
    }

    @Test
    fun `cancel after last parent getter is not a successful cursor`() {
        var canceled = false
        val leaf = object : TestDir(6) {
            override val parent: VfsObject?
                get() {
                    canceled = true
                    return null
                }
        }
        resolver.stub {
            on { resolve(any(), any()) } doReturn Result.success(leaf)
        }
        callback.stub {
            on { checkForCancel() } doAnswer {
                if (canceled) throw OperationCanceledException("Canceled")
            }
        }
        schema.stub {
            on { resolved(any()) } doAnswer {
                val obj = it.getArgument<VfsObject>(0)
                Schema.Content.Dir(obj.uri, obj.name, obj.description, null, false)
            }
        }
        assertThrows(OperationCanceledException::class.java) {
            ResolveOperation(leaf.uri, resolver, schema, callback).call()
        }
        verify(resolver).resolve(eq(leaf.uri), any())
        verify(callback, atLeast(1)).checkForCancel()
        verify(schema).resolved(leaf)
    }

    @Test
    fun `resolve dir with progress`() {
        resolver.stub {
            on { resolve(any(), any()) } doAnswer {
                it.getArgument<ProgressCallback>(1).onProgressUpdate(12, 34)
                Result.success(dir)
            }
        }
        val dirParent = requireNotNull(dir.parent)
        val dirParentObject = dirParent.run {
            Schema.Content.Dir(uri, name, description, null, false)
        }
        val dirParentParent = requireNotNull(dirParent.parent)
        val dirParentParentObject = dirParentParent.run {
            Schema.Content.Dir(uri, name, description, null, false)
        }
        assertEquals(null, dirParentParent.parent)
        schema.stub {
            on { resolved(dir) } doReturn dirObject
            on { resolved(dirParent) } doReturn dirParentObject
            on { resolved(dirParentParent) } doReturn dirParentParentObject
        }
        with(ResolveOperation(dir.uri, resolver, schema, callback)) {
            requireNotNull(call()).run {
                assertEquals(3, count)
                moveToFirst()
                assertEquals(dirObject, Schema.Object.parse(this) as Schema.Content.Dir)
                moveToNext()
                assertEquals(dirParentObject, Schema.Object.parse(this) as Schema.Content.Dir)
                moveToNext()
                assertEquals(dirParentParentObject, Schema.Object.parse(this) as Schema.Content.Dir)
            }
            status().run {
                assertEquals(1, count)
                moveToFirst()
                assertEquals(
                    Schema.Status.Progress(12, 34),
                    Schema.Object.parse(this) as Schema.Status.Progress
                )
            }
        }
        inOrder(resolver, schema, callback) {
            verify(resolver).resolve(eq(dir.uri), any())
            verify(callback).checkForCancel()
            verify(callback).onStatusChanged()
            verify(schema).resolved(dir)
            verify(schema).resolved(dirParent)
            verify(schema).resolved(dirParentParent)
        }
        verify(callback, times(8)).checkForCancel()
    }
}
