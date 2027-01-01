package com.pawnai.reader

import android.app.Application

class ReaderApp : Application() {
    val model by lazy { AppModel(this) }
}
