package com.frankegan.scottish_stv.data

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import java.io.FileInputStream
import java.io.InputStream


/**
 * Created by @author frankegan on 3/4/23.
 */
object FirebaseAdmin {
    private val serviceAccount: FileInputStream = FileInputStream(
        "src/main/resources/scottish-stv-firebase-adminsdk-i83lk-2e3866db56.json"
    )

    private val options: FirebaseOptions = FirebaseOptions.builder()
        .setCredentials(GoogleCredentials.fromStream(serviceAccount))
        .build()

    fun init(): FirebaseApp = FirebaseApp.initializeApp(options)
}