package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.plugins.ConnectionHolder
import java.sql.Connection
import java.sql.DriverManager
import kotlin.reflect.KProperty

/**
 * Created by @author frankegan on 4/26/25.
 */
class MockConnectionHolder: ConnectionHolder {

    private val connection = DriverManager.getConnection("jdbc:h2:mem:test;DB_CLOSE_DELAY=-1", "root", "")

    override fun getValue(thisRef: Any?, property: KProperty<*>): Connection = connection
}