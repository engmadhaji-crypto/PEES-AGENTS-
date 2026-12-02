package com.pees.app;

import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "documents")
public class RoomDocument {
    @PrimaryKey
    @androidx.annotation.NonNull
    public String id;
    public String payload;
    public long updatedAt;

    public RoomDocument(@androidx.annotation.NonNull String id, String payload, long updatedAt) {
        this.id = id;
        this.payload = payload;
        this.updatedAt = updatedAt;
    }
}
