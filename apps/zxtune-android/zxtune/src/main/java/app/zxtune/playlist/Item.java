/**
 * @file
 * @brief Database (metadata) item
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.playlist;

import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import app.zxtune.TimeStamp;
import app.zxtune.core.Identifier;
import app.zxtune.core.Module;
import app.zxtune.core.ModuleAttributes;
import app.zxtune.playback.Track;

public class Item {

    private final long id;
    private final Track track;

    public Item(Cursor cursor) {
        this.id = cursor.getLong(Database.Tables.Playlist.Fields._id.ordinal());
        this.track =
                new Track(
                        Identifier.parse(
                                cursor.getString(
                                        Database.Tables.Playlist.Fields.location.ordinal())),
                        getStringOrEmpty(cursor, Database.Tables.Playlist.Fields.title),
                        getStringOrEmpty(cursor, Database.Tables.Playlist.Fields.author),
                        TimeStamp.fromMilliseconds(
                                cursor.getInt(Database.Tables.Playlist.Fields.duration.ordinal())));
    }

    public Item(Identifier location, Module module) {
        this.id = -1;
        this.track =
                new Track(
                        location,
                        module.getProperty(ModuleAttributes.TITLE, ""),
                        module.getProperty(ModuleAttributes.AUTHOR, ""),
                        module.getDuration());
    }

    public Item(Identifier location, String title, String author, TimeStamp duration) {
        this.id = -1;
        this.track = new Track(location, title, author, duration);
    }

    public Item(Track track) {
        this.id = -1;
        this.track = track;
    }

    public Item() {
        this.id = -1;
        this.track = new Track(Identifier.EMPTY, "", "", TimeStamp.EMPTY);
    }

    public final Uri getUri() {
        return PlaylistQuery.uriFor(id);
    }

    public final Track getTrack() {
        return track;
    }

    public ContentValues toContentValues() {
        final ContentValues values = new ContentValues();
        values.put(Database.Tables.Playlist.Fields.location.name(), track.getDataId().toString());
        values.put(Database.Tables.Playlist.Fields.author.name(), track.getAuthor());
        values.put(Database.Tables.Playlist.Fields.title.name(), track.getTitle());
        values.put(
                Database.Tables.Playlist.Fields.duration.name(),
                track.getDuration().toMilliseconds());
        return values;
    }

    private static String getStringOrEmpty(Cursor cursor, Database.Tables.Playlist.Fields field) {
        final String value = cursor.getString(field.ordinal());
        return value != null ? value : "";
    }
}
