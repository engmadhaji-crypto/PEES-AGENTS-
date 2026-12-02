package com.pees.app;

import androidx.room.Dao;
import androidx.room.Database;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.RoomDatabase;

@Dao
interface RoomDocumentDao {
    @Query("SELECT * FROM documents WHERE id = :id LIMIT 1")
    RoomDocument find(String id);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void save(RoomDocument document);

    @Query("DELETE FROM documents WHERE id = :id")
    void delete(String id);
}

@Database(entities = {RoomDocument.class}, version = 1, exportSchema = false)
public abstract class PessRoomDatabase extends RoomDatabase {
    abstract RoomDocumentDao documents();
}
