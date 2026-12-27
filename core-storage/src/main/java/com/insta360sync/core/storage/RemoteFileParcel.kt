package com.insta360sync.core.storage

import android.os.Parcel
import android.os.Parcelable
import androidx.annotation.Keep

@Keep
data class RemoteFileParcel(
    val absolutePath: String,
    val relativePath: String,
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
) : Parcelable {
    constructor(parcel: Parcel) : this(
        absolutePath = parcel.readString().orEmpty(),
        relativePath = parcel.readString().orEmpty(),
        fileName = parcel.readString().orEmpty(),
        sizeBytes = parcel.readLong(),
        lastModifiedMs = parcel.readLong()
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(absolutePath)
        parcel.writeString(relativePath)
        parcel.writeString(fileName)
        parcel.writeLong(sizeBytes)
        parcel.writeLong(lastModifiedMs)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<RemoteFileParcel> {
        override fun createFromParcel(parcel: Parcel): RemoteFileParcel = RemoteFileParcel(parcel)
        override fun newArray(size: Int): Array<RemoteFileParcel?> = arrayOfNulls(size)
    }
}
