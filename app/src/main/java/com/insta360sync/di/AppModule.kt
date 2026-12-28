package com.insta360sync.di

import android.content.Context
import androidx.room.Room
import com.insta360sync.auth.DriveAuthManager
import com.insta360sync.core.database.SyncCatalogDao
import com.insta360sync.core.database.SyncCatalogDatabase
import com.insta360sync.core.database.SyncPreferencesRepository
import com.insta360sync.core.drive.DriveAccessTokenProvider
import com.insta360sync.core.drive.GoogleDriveClient
import com.insta360sync.core.drive.LoopbackGoogleOAuthClient
import com.insta360sync.core.storage.InstaStorageBridge
import com.insta360sync.core.storage.adb.BuiltInAdbStorageBridge
import com.insta360sync.core.sync.ClipThumbnailExtractor
import com.insta360sync.core.sync.SyncOrchestrator
import com.insta360sync.core.sync.SyncWorkScheduler
import com.insta360sync.pairing.WirelessPairingNotificationManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = GoogleDriveClient.defaultHttpClient()

    @Provides
    @Singleton
    fun provideLoopbackOAuthClient(httpClient: OkHttpClient): LoopbackGoogleOAuthClient =
        LoopbackGoogleOAuthClient(httpClient = httpClient)

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): SyncCatalogDatabase =
        Room.databaseBuilder(
            context,
            SyncCatalogDatabase::class.java,
            SyncCatalogDatabase.DATABASE_NAME
        ).fallbackToDestructiveMigration().build()

    @Provides
    fun provideSyncCatalogDao(db: SyncCatalogDatabase): SyncCatalogDao = db.syncCatalogDao()

    @Provides
    @Singleton
    fun provideSyncPreferencesRepository(@ApplicationContext context: Context): SyncPreferencesRepository =
        SyncPreferencesRepository(context)

    @Provides
    @Singleton
    fun provideInstaStorageBridge(@ApplicationContext context: Context): InstaStorageBridge =
        BuiltInAdbStorageBridge(context)

    @Provides
    @Singleton
    fun provideWirelessPairingNotificationManager(
        @ApplicationContext context: Context,
        storageBridge: InstaStorageBridge
    ): WirelessPairingNotificationManager = WirelessPairingNotificationManager(context, storageBridge)

    @Provides
    @Singleton
    fun provideDriveAuthManager(
        @ApplicationContext context: Context,
        prefsRepo: SyncPreferencesRepository,
        oauthClient: LoopbackGoogleOAuthClient
    ): DriveAuthManager = DriveAuthManager(context, prefsRepo, oauthClient)

    @Provides
    @Singleton
    fun provideDriveAccessTokenProvider(manager: DriveAuthManager): DriveAccessTokenProvider =
        manager

    @Provides
    @Singleton
    fun provideGoogleDriveClient(
        tokenProvider: DriveAccessTokenProvider,
        httpClient: OkHttpClient
    ): GoogleDriveClient = GoogleDriveClient(
        tokenProvider = tokenProvider,
        httpClient = httpClient
    )

    @Provides
    @Singleton
    fun provideClipThumbnailExtractor(
        @ApplicationContext context: Context,
        storageBridge: InstaStorageBridge
    ): ClipThumbnailExtractor = ClipThumbnailExtractor(context, storageBridge)

    @Provides
    @Singleton
    fun provideSyncOrchestrator(
        storageBridge: InstaStorageBridge,
        driveClient: GoogleDriveClient,
        tokenProvider: DriveAccessTokenProvider,
        catalogDao: SyncCatalogDao,
        prefsRepo: SyncPreferencesRepository,
        thumbnailExtractor: ClipThumbnailExtractor
    ): SyncOrchestrator = SyncOrchestrator(
        storageBridge = storageBridge,
        driveClient = driveClient,
        tokenProvider = tokenProvider,
        catalogDao = catalogDao,
        prefsRepo = prefsRepo,
        thumbnailExtractor = thumbnailExtractor
    )

    @Provides
    @Singleton
    fun provideSyncWorkScheduler(
        @ApplicationContext context: Context,
        prefsRepo: SyncPreferencesRepository
    ): SyncWorkScheduler = SyncWorkScheduler(context, prefsRepo)
}
