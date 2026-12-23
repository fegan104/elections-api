package com.frankegan.scottish_stv.data

import com.google.auth.oauth2.GoogleCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val credentials by lazy {
    GoogleCredentials.getApplicationDefault().createScoped("https://www.googleapis.com/auth/cloud-platform")
}

/** The Cloud Run service account's token for calling Google Cloud, from the metadata server. */
internal suspend fun googleAccessToken(): String = withContext(Dispatchers.IO) {
    credentials.refreshIfExpired()
    credentials.accessToken.tokenValue
}
