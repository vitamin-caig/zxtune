/**
 * @file
 * @brief Composite root helper
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.fs;

import android.net.Uri;
import android.os.OperationCanceledException;
import androidx.annotation.Nullable;
import androidx.core.util.ObjectsCompat;
import app.zxtune.Log;
import app.zxtune.utils.CancellationKt;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;

class VfsRootComposite extends StubObject implements VfsRoot {

    private static final String TAG = VfsRootComposite.class.getName();

    @Nullable private final String scheme;
    private final Uri uri;
    private final ArrayList<VfsRoot> subRoots;

    VfsRootComposite(@Nullable String scheme) {
        this.scheme = scheme;
        this.uri = scheme != null ? Uri.fromParts(scheme, "", "") : Uri.EMPTY;
        this.subRoots = new ArrayList<>();
    }

    final void addSubroot(VfsRoot root) {
        subRoots.add(root);
    }

    @Override
    @Nullable
    public VfsObject getParent() {
        return null;
    }

    @Override
    @Nullable
    public VfsObject resolve(Uri uri) throws IOException {
        if (matchScheme(uri.getScheme())) {
            return this;
        }
        Exception failure = null;
        for (VfsRoot root : subRoots) {
            try {
                final VfsObject obj = root.resolve(uri);
                if (obj != null) {
                    return obj;
                }
            } catch (OperationCanceledException | CancellationException e) {
                throw e;
            } catch (Exception e) {
                if (CancellationKt.isThreadInterruption(e)) {
                    Thread.currentThread().interrupt();
                    final CancellationException cancellation =
                            new CancellationException(e.getMessage());
                    cancellation.initCause(e);
                    throw cancellation;
                }
                Log.w(TAG, e, "Failed to resolve %s", uri.toString());
                if (failure == null) {
                    failure = e;
                }
            }
        }
        if (failure instanceof IOException) {
            throw (IOException) failure;
        } else if (failure != null) {
            throw new IOException(failure);
        }
        return null;
    }

    private boolean matchScheme(@Nullable String scheme) {
        return ObjectsCompat.equals(this.scheme, scheme);
    }

    @Override
    public void enumerate(Visitor visitor) {
        for (VfsRoot root : subRoots) {
            visitor.onDir(root);
        }
    }

    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public String getName() {
        return getDescription();
    }
}
