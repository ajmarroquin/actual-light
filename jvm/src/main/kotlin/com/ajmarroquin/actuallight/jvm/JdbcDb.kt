package com.ajmarroquin.actuallight.jvm

import com.ajmarroquin.actuallight.core.SqlDb
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.Types

class JdbcDb(file: File) : SqlDb {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath)
    private var depth = 0

    private fun bind(st: PreparedStatement, args: Array<out Any?>) {
        args.forEachIndexed { i, a ->
            when (a) {
                null -> st.setNull(i + 1, Types.NULL)
                is Long -> st.setLong(i + 1, a)
                is Int -> st.setLong(i + 1, a.toLong())
                is Double -> st.setDouble(i + 1, a)
                is String -> st.setString(i + 1, a)
                is ByteArray -> st.setBytes(i + 1, a)
                is Boolean -> st.setLong(i + 1, if (a) 1 else 0)
                else -> error("can't bind ${a::class}")
            }
        }
    }

    override fun query(sql: String, vararg args: Any): List<Map<String, Any?>> =
        conn.prepareStatement(sql).use { st ->
            bind(st, args)
            st.executeQuery().use { rs ->
                val md = rs.metaData
                val out = ArrayList<Map<String, Any?>>()
                while (rs.next()) {
                    val row = HashMap<String, Any?>()
                    for (i in 1..md.columnCount) {
                        val v = rs.getObject(i)
                        row[md.getColumnLabel(i)] =
                            when (v) {
                                is Int -> v.toLong()
                                is Float -> v.toDouble()
                                else -> v
                            }
                    }
                    out += row
                }
                out
            }
        }

    override fun exec(sql: String, vararg args: Any?) {
        conn.prepareStatement(sql).use { st ->
            bind(st, args)
            st.execute()
        }
    }

    override fun <T> transaction(block: () -> T): T {
        if (depth > 0) return block()
        conn.createStatement().use { it.execute("BEGIN IMMEDIATE") }
        depth++
        try {
            val r = block()
            conn.createStatement().use { it.execute("COMMIT") }
            return r
        } catch (e: Throwable) {
            conn.createStatement().use { it.execute("ROLLBACK") }
            throw e
        } finally {
            depth--
        }
    }

    override fun close() = conn.close()
}
