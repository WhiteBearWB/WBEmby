package com.whitebear.emby

import android.app.Application
import com.whitebear.emby.core.data.ServiceLocator
import com.whitebear.emby.core.data.impl.EmbyRepositoryImpl
import com.whitebear.emby.core.data.impl.PrefsStoreImpl
import com.whitebear.emby.core.data.impl.SessionStoreImpl
import com.whitebear.emby.core.net.ImageCacheConfig

class EmbyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ImageCacheConfig.install(this)
        ServiceLocator.sessionStore = SessionStoreImpl(this)
        ServiceLocator.prefsStore = PrefsStoreImpl(this)
        ServiceLocator.repository = EmbyRepositoryImpl(this, ServiceLocator.sessionStore)
    }
}