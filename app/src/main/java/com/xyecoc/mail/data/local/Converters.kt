package com.xyecoc.mail.data.local

import androidx.room.TypeConverter
import com.google.gson.reflect.TypeToken
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.model.Attachment

class Converters {
    @TypeConverter
    fun fromAttachmentList(list: List<Attachment>?): String? {
        if (list == null) return null
        return ApiService.sharedGson.toJson(list)
    }

    @TypeConverter
    fun toAttachmentList(json: String?): List<Attachment>? {
        if (json == null) return null
        return ApiService.sharedGson.fromJson(json, ATTACHMENT_LIST_TYPE)
    }

    @TypeConverter
    fun fromStringList(list: List<String>?): String? {
        if (list == null) return null
        return ApiService.sharedGson.toJson(list)
    }

    @TypeConverter
    fun toStringList(json: String?): List<String>? {
        if (json == null) return null
        return ApiService.sharedGson.fromJson(json, STRING_LIST_TYPE)
    }

    companion object {
        private val ATTACHMENT_LIST_TYPE = object : TypeToken<List<Attachment>>() {}.type
        private val STRING_LIST_TYPE = object : TypeToken<List<String>>() {}.type
    }
}
