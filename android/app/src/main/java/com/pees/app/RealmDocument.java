package com.pees.app;

import io.realm.RealmObject;
import io.realm.annotations.PrimaryKey;

public class RealmDocument extends RealmObject {
    @PrimaryKey
    private String id = "main";
    private String payload = "";
    private long updatedAt = 0L;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getPayload() { return payload; }
    public void setPayload(String payload) { this.payload = payload; }
    public long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(long updatedAt) { this.updatedAt = updatedAt; }
}
