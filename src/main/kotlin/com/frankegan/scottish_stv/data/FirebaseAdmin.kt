package com.frankegan.scottish_stv.data

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import java.io.InputStream


/**
 * Created by @author frankegan on 3/4/23.
 */
object FirebaseAdmin {
    private val serviceAccount: InputStream? =
        this::class.java.classLoader.getResourceAsStream("firebase-service-account.json")

    private val options: FirebaseOptions = FirebaseOptions.builder()
        .setCredentials(GoogleCredentials.fromStream(serviceAccount))
        .build()

//    fun init(): FirebaseApp = FirebaseApp.initializeApp(options)

    init {
        FirebaseApp.initializeApp(options)
    }

    val auth: FirebaseAuth get() = FirebaseAuth.getInstance()
}