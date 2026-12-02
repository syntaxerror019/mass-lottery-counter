package com.example.ticketreader

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel

data class PendingScan(
    val countedNumber: String?,
    val readNumber: String?,
    val crop: Bitmap?,
    val rawText: String?
)

class ScanViewModel(application: Application) : AndroidViewModel(application) {

    val tally = TallyRepository(application)

    var pendingScan: PendingScan? = null
    var lastAdded: TallyEntry? = null
}
