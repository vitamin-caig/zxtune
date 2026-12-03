/**
 * @file
 * @brief Implementation of Iterator based on playlist database
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playback;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.Nullable;
import app.zxtune.Log;
import app.zxtune.R;
import app.zxtune.TimeStamp;
import app.zxtune.core.Identifier;
import app.zxtune.core.Module;
import app.zxtune.core.Player;
import app.zxtune.core.Scanner;
import app.zxtune.playlist.DatabaseIterator;
import java.io.IOException;

class PlaylistIterator implements Iterator {

    private static final String TAG = PlaylistIterator.class.getName();

    private final IteratorFactory.NavigationMode navigation;
    private DatabaseIterator delegate;
    @Nullable private PlayableItem item;

    PlaylistIterator(Context context, Uri id, IteratorFactory.NavigationMode mode)
            throws IOException {
        this.navigation = mode;
        this.delegate = new DatabaseIterator(context, id);
        if (!updateItem(delegate) && !next()) {
            throw new IOException(context.getString(R.string.no_tracks_found));
        }
    }

    @Override
    public PlayableItem getItem() {
        PlayableItem result = item;
        item = null;
        return result;
    }

    @Override
    public boolean next() {
        for (DatabaseIterator it = getNext(delegate); it.isValid(); it = getNext(it)) {
            if (updateItem(it)) {
                delegate = it;
                return true;
            }
        }
        return false;
    }

    private DatabaseIterator getNext(DatabaseIterator it) {
        switch (navigation.get()) {
            case LOOPED:
                final DatabaseIterator next = it.getNext();
                return next.isValid() ? next : it.getFirst();
            case SHUFFLE:
                return it.getRandom();
            default:
                return it.getNext();
        }
    }

    @Override
    public boolean prev() {
        for (DatabaseIterator it = getPrev(delegate); it.isValid(); it = getPrev(it)) {
            if (updateItem(it)) {
                delegate = it;
                return true;
            }
        }
        return false;
    }

    private DatabaseIterator getPrev(DatabaseIterator it) {
        switch (navigation.get()) {
            case LOOPED:
                final DatabaseIterator prev = it.getPrev();
                return prev.isValid() ? prev : it.getLast();
            case SHUFFLE:
                return it.getRandom();
            default:
                return delegate.getPrev();
        }
    }

    private boolean updateItem(DatabaseIterator iter) {
        final PlayableItem cur = item;
        loadItem(iter);
        return cur != item;
    }

    private void loadItem(DatabaseIterator iter) {
        final app.zxtune.playlist.Item meta = iter.getItem();
        if (meta == null) {
            return;
        }
        Scanner.analyzeIdentifier(
                meta.getLocation(),
                new Scanner.Callback() {

                    @Override
                    public void onModule(Identifier id, Module module) {
                        final PlayableItem fileItem = new AsyncScanner.FileItem(id, module);
                        if (item != null) {
                            item.release();
                        }
                        item = new PlaylistItem(meta, fileItem);
                    }

                    @Override
                    public void onError(Identifier id, Exception e) {
                        Log.w(TAG, e, "Ignore error for " + id);
                    }
                });
    }

    private static class PlaylistItem implements PlayableItem {

        private final app.zxtune.playlist.Item meta;
        private final PlayableItem content;

        PlaylistItem(app.zxtune.playlist.Item meta, PlayableItem content) {
            this.meta = meta;
            this.content = content;
        }

        @Override
        public Uri getId() {
            return meta.getUri();
        }

        @Override
        public Identifier getDataId() {
            return content.getDataId();
        }

        @Override
        public String getTitle() {
            return meta.getTitle();
        }

        @Override
        public String getAuthor() {
            return meta.getAuthor();
        }

        @Override
        public String getProgram() {
            return content.getProgram();
        }

        @Override
        public String getComment() {
            return content.getComment();
        }

        @Override
        public String getStrings() {
            return content.getStrings();
        }

        @Override
        public TimeStamp getDuration() {
            return meta.getDuration();
        }

        @Override
        public long getSize() {
            return content.getSize();
        }

        @Override
        public Player createPlayer(int samplerate) {
            return content.createPlayer(samplerate);
        }

        @Override
        public void release() {
            content.release();
        }

        @Override
        public long getProperty(String name, long defVal) {
            return content.getProperty(name, defVal);
        }

        @Override
        public String getProperty(String name, String defVal) {
            return content.getProperty(name, defVal);
        }

        @Override
        public byte[] getProperty(String name, byte[] defVal) {
            return content.getProperty(name, defVal);
        }
    }
}
