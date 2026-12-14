package com.example.jsonkatalog   // <<< GANTI sama persis dengan package project kamu (baris pertama file lama)

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.NumberFormat
import java.util.Locale

// =====================================================================
//  WARNA
// =====================================================================
private val Ink = Color(0xFF111827)
private val Abu = Color(0xFF6B7280)
private val Bg = Color(0xFFF4F7FA)
private val Garis = Color(0xFFE2E8F0)
private val Teal = Color(0xFF0E7490)

// =====================================================================
//  SUMBER DATA: file JSON milik sendiri yang disimpan di GitHub
//  >>> Format: https://raw.githubusercontent.com/<username>/<nama-repo>/<branch>/produk.json
//  >>> GANTI kalau nama repo atau branch kamu berbeda.
// =====================================================================
private const val URL_API = "https://raw.githubusercontent.com/ryuuzyy/data-produk/main/produk.json"

private val LokalID = Locale("id", "ID")

// =====================================================================
//  1) MODEL DATA
// =====================================================================
private data class Produk(
    val id: Int,
    val nama: String,
    val deskripsi: String,
    val kategori: String,
    val merek: String,
    val harga: Long,
    val rating: Double,
    val stok: Int,
    val tag: String,
    val favorit: Boolean = false     // hanya ada di penyimpanan lokal, tidak berasal dari server
)

private enum class Sumber { BELUM, SERVER, LOKAL }

// =====================================================================
//  2) ASYNCHRONOUS REQUEST: mengambil teks JSON dari internet
//     Fungsi ini TIDAK boleh jalan di main thread. Ia dipanggil lewat
//     withContext(Dispatchers.IO) supaya tampilan tidak membeku.
// =====================================================================
private fun ambilJson(alamat: String): String {
    val koneksi = URL(alamat).openConnection() as HttpURLConnection
    try {
        koneksi.requestMethod = "GET"
        koneksi.connectTimeout = 10_000
        koneksi.readTimeout = 10_000
        if (koneksi.responseCode != HttpURLConnection.HTTP_OK) {
            throw IOException("Server membalas kode ${koneksi.responseCode}")
        }
        return koneksi.inputStream.bufferedReader().use { it.readText() }
    } finally {
        koneksi.disconnect()
    }
}

// =====================================================================
//  3) JSON PARSING: mengubah teks JSON menjadi objek Produk
//     Bentuk JSON:  { "produk": [ { "id":1, "nama":"Laptop", "tag":["a","b"], ... }, ... ] }
// =====================================================================
private fun parseProduk(json: String): List<Produk> {
    val hasil = mutableListOf<Produk>()
    val larikProduk = JSONObject(json).getJSONArray("produk")        // objek -> larik
    for (i in 0 until larikProduk.length()) {
        val o = larikProduk.getJSONObject(i)                         // larik -> objek
        // "tag" adalah larik di dalam objek (JSON bersarang)
        val larikTag = o.optJSONArray("tag")
        val daftarTag = mutableListOf<String>()
        if (larikTag != null) {
            for (j in 0 until larikTag.length()) daftarTag.add(larikTag.getString(j))
        }
        hasil.add(
            Produk(
                id = o.getInt("id"),
                nama = o.getString("nama"),
                deskripsi = o.optString("deskripsi", ""),
                kategori = o.optString("kategori", ""),
                merek = o.optString("merek", "-"),      // kalau field tidak ada, dipakai nilai bawaan
                harga = o.optLong("harga", 0L),
                rating = o.optDouble("rating", 0.0),
                stok = o.optInt("stok", 0),
                tag = daftarTag.joinToString(", ")
            )
        )
    }
    return hasil
}

// =====================================================================
//  4) PENYIMPANAN DATA: database lokal SQLite
//     Data dari server disimpan di HP, sehingga tetap bisa dilihat saat
//     offline. Kolom "favorit" hanya ada di database lokal.
// =====================================================================
private class ProdukDb(context: Context) : SQLiteOpenHelper(context, "produk.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE produk (
                id INTEGER PRIMARY KEY,
                nama TEXT, deskripsi TEXT, kategori TEXT, merek TEXT,
                harga INTEGER, rating REAL, stok INTEGER, tag TEXT,
                favorit INTEGER NOT NULL DEFAULT 0
            )"""
        )
    }

    // Dipanggil otomatis saat nomor versi database dinaikkan (di sini 1 -> 2): tabel lama dibuang dan dibuat ulang.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS produk")
        onCreate(db)
    }

    // Simpan hasil parsing. Data lama diperbarui, data baru ditambah, status favorit TIDAK ditimpa.
    // Data yang sudah tidak ada di server ikut dihapus dari HP.
    fun simpanSemua(daftar: List<Produk>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (p in daftar) {
                val v = ContentValues().apply {
                    put("nama", p.nama)
                    put("deskripsi", p.deskripsi)
                    put("kategori", p.kategori)
                    put("merek", p.merek)
                    put("harga", p.harga)
                    put("rating", p.rating)
                    put("stok", p.stok)
                    put("tag", p.tag)
                }
                val diperbarui = db.update("produk", v, "id = ?", arrayOf(p.id.toString()))
                if (diperbarui == 0) {
                    v.put("id", p.id)
                    v.put("favorit", 0)
                    db.insert("produk", null, v)
                }
            }
            if (daftar.isNotEmpty()) {
                val idDariServer = daftar.joinToString(",") { it.id.toString() }
                db.delete("produk", "id NOT IN ($idDariServer)", null)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun semua(): List<Produk> {
        val hasil = mutableListOf<Produk>()
        readableDatabase.rawQuery(
            "SELECT id, nama, deskripsi, kategori, merek, harga, rating, stok, tag, favorit FROM produk ORDER BY id",
            null
        ).use { c ->
            while (c.moveToNext()) {
                hasil.add(
                    Produk(
                        id = c.getInt(0),
                        nama = c.getString(1) ?: "",
                        deskripsi = c.getString(2) ?: "",
                        kategori = c.getString(3) ?: "",
                        merek = c.getString(4) ?: "-",
                        harga = c.getLong(5),
                        rating = c.getDouble(6),
                        stok = c.getInt(7),
                        tag = c.getString(8) ?: "",
                        favorit = c.getInt(9) == 1
                    )
                )
            }
        }
        return hasil
    }

    fun setFavorit(id: Int, favorit: Boolean) {
        val v = ContentValues().apply { put("favorit", if (favorit) 1 else 0) }
        writableDatabase.update("produk", v, "id = ?", arrayOf(id.toString()))
    }
}

// Format angka ke Rupiah, contoh: 8999000 -> "Rp 8.999.000"
private fun rupiah(harga: Long) = "Rp " + NumberFormat.getInstance(LokalID).format(harga)

private fun angkaRating(rating: Double) = String.format(LokalID, "%.1f", rating)

// =====================================================================
//  ACTIVITY
// =====================================================================
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Teal)) {
                AppRoot()
            }
        }
    }
}

// =====================================================================
//  5) DATA DISPLAY: layar utama (alur: tampilkan data lokal -> ambil dari server -> simpan -> tampilkan)
// =====================================================================
@Composable
private fun AppRoot() {
    val context = LocalContext.current
    val db = remember { ProdukDb(context) }
    val scope = rememberCoroutineScope()

    var daftar by remember { mutableStateOf<List<Produk>>(emptyList()) }
    var memuat by remember { mutableStateOf(false) }
    var sumber by remember { mutableStateOf(Sumber.BELUM) }
    var pesan by remember { mutableStateOf("") }
    var cari by remember { mutableStateOf("") }
    var tabFavorit by remember { mutableStateOf(false) }
    var detailId by remember { mutableStateOf<Int?>(null) }

    // Mengambil data dari server (berjalan di latar belakang / coroutine)
    fun muatDariServer() {
        scope.launch {
            memuat = true
            try {
                // a. request ke internet (thread IO)
                val json = withContext(Dispatchers.IO) { ambilJson(URL_API) }
                // b. parsing JSON -> daftar Produk
                val hasil = parseProduk(json)
                // c. simpan ke database lokal, lalu baca ulang dari database
                withContext(Dispatchers.IO) { db.simpanSemua(hasil) }
                daftar = withContext(Dispatchers.IO) { db.semua() }
                sumber = Sumber.SERVER
                pesan = "Berhasil memuat ${hasil.size} produk dari server dan menyimpannya di HP."
            } catch (e: CancellationException) {
                throw e
            } catch (e: JSONException) {
                sumber = if (daftar.isEmpty()) Sumber.BELUM else Sumber.LOKAL
                pesan = "Format JSON tidak sesuai. " + if (daftar.isEmpty()) "Belum ada data tersimpan." else "Menampilkan data tersimpan."
            } catch (e: IOException) {
                sumber = if (daftar.isEmpty()) Sumber.BELUM else Sumber.LOKAL
                val sebab = if (e.message?.startsWith("Server") == true) {
                    "${e.message}. Periksa alamat URL data."
                } else {
                    "Tidak ada koneksi internet."
                }
                pesan = sebab + if (daftar.isEmpty()) " Belum ada data tersimpan." else " Menampilkan data tersimpan."
            } catch (e: Exception) {
                sumber = if (daftar.isEmpty()) Sumber.BELUM else Sumber.LOKAL
                pesan = "Terjadi kesalahan: ${e.message}"
            } finally {
                memuat = false
            }
        }
    }

    // Saat aplikasi dibuka: tampilkan dulu data lokal (cepat), lalu coba perbarui dari server
    LaunchedEffect(Unit) {
        daftar = withContext(Dispatchers.IO) { db.semua() }
        if (daftar.isNotEmpty()) sumber = Sumber.LOKAL
        muatDariServer()
    }

    val tampil = remember(daftar, cari, tabFavorit) {
        val q = cari.trim().lowercase()
        daftar
            .filter { !tabFavorit || it.favorit }
            .filter { q.isEmpty() || it.nama.lowercase().contains(q) || it.kategori.lowercase().contains(q) || it.merek.lowercase().contains(q) }
    }
    val jumlahFavorit = daftar.count { it.favorit }

    fun ubahFavorit(p: Produk) {
        scope.launch {
            withContext(Dispatchers.IO) { db.setFavorit(p.id, !p.favorit) }
            daftar = withContext(Dispatchers.IO) { db.semua() }
        }
    }

    Scaffold(containerColor = Bg) { inner ->
        Column(
            Modifier
                .padding(inner)
                .fillMaxSize()
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(16.dp))
            Text("Katalog Produk", color = Ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("Data JSON dari internet, disimpan di HP", color = Abu, fontSize = 14.sp)
            Spacer(Modifier.height(14.dp))

            StatusBanner(memuat, sumber, pesan, daftar.size)

            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Pilihan("Semua (${daftar.size})", !tabFavorit) { tabFavorit = false }
                Pilihan("Favorit ($jumlahFavorit)", tabFavorit) { tabFavorit = true }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { muatDariServer() }, enabled = !memuat) { Text("Muat Ulang") }
            }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = cari,
                onValueChange = { cari = it },
                label = { Text("Cari nama / kategori / merek") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))

            if (tampil.isEmpty() && !memuat) {
                Text(
                    when {
                        daftar.isEmpty() -> "Belum ada data. Pastikan internet aktif lalu ketuk \"Muat Ulang\"."
                        tabFavorit && cari.isBlank() -> "Belum ada produk favorit."
                        else -> "Tidak ada data yang cocok."
                    },
                    color = Abu, modifier = Modifier.padding(top = 16.dp)
                )
            }

            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(tampil, key = { it.id }) { p ->
                    ProdukCard(p, onClick = { detailId = p.id }, onFavorit = { ubahFavorit(p) })
                }
            }
        }
    }

    // Dialog detail produk
    val detail = daftar.firstOrNull { it.id == detailId }
    if (detail != null) {
        AlertDialog(
            onDismissRequest = { detailId = null },
            title = { Text(detail.nama) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(detail.deskripsi, color = Ink, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    BarisInfo("Kategori", detail.kategori)
                    BarisInfo("Merek", detail.merek)
                    BarisInfo("Harga", rupiah(detail.harga))
                    BarisInfo("Rating", angkaRating(detail.rating))
                    BarisInfo("Stok", detail.stok.toString())
                    BarisInfo("Tag", detail.tag.ifEmpty { "-" })
                }
            },
            confirmButton = {
                TextButton(onClick = { ubahFavorit(detail) }) {
                    Text(if (detail.favorit) "Hapus dari Favorit" else "Simpan ke Favorit")
                }
            },
            dismissButton = { TextButton(onClick = { detailId = null }) { Text("Tutup") } }
        )
    }
}

// =====================================================================
//  KOMPONEN TAMPILAN
// =====================================================================
@Composable
private fun StatusBanner(memuat: Boolean, sumber: Sumber, pesan: String, jumlahLokal: Int) {
    val gelap = !memuat && sumber == Sumber.LOKAL
    val bg = if (gelap) Ink else Color(0xFFE0F2FE)
    val fg = if (gelap) Color.White else Teal
    val judul = when {
        memuat -> "MEMUAT"
        sumber == Sumber.SERVER -> "DATA DARI SERVER"
        sumber == Sumber.LOKAL -> "DATA TERSIMPAN DI HP"
        else -> "BELUM ADA DATA"
    }
    val isi = when {
        memuat -> "Mengambil data dari server..."
        pesan.isNotEmpty() -> pesan
        else -> "$jumlahLokal produk di database lokal."
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(judul, color = fg, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 2.sp)
            if (memuat) {
                Spacer(Modifier.width(10.dp))
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = fg)
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(isi, color = fg, fontSize = 13.sp)
    }
}

@Composable
private fun ProdukCard(p: Produk, onClick: () -> Unit, onFavorit: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .border(1.dp, Garis, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Text(p.nama, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (p.favorit) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "Favorit", color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .border(1.dp, Ink, RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("${p.merek}  ·  ${p.kategori}", color = Abu, fontSize = 13.sp)
        Text(
            "${rupiah(p.harga)}  ·  Rating ${angkaRating(p.rating)}  ·  Stok ${p.stok}",
            color = Abu, fontSize = 13.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onFavorit) { Text(if (p.favorit) "Hapus Favorit" else "+ Favorit") }
            Text("Ketuk untuk detail  ›", color = Teal, fontSize = 12.sp)
        }
    }
}

@Composable
private fun BarisInfo(label: String, nilai: String) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text(label, color = Abu, fontSize = 13.sp, modifier = Modifier.width(80.dp))
        Text(nilai, color = Ink, fontSize = 13.sp)
    }
}

// Tombol pilihan. Terpilih = terisi penuh + huruf tebal (tidak hanya beda warna)
@Composable
private fun Pilihan(teks: String, aktif: Boolean, onClick: () -> Unit) {
    Text(
        teks,
        color = if (aktif) Color.White else Ink,
        fontSize = 14.sp,
        fontWeight = if (aktif) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (aktif) Teal else Color.White)
            .border(1.dp, if (aktif) Teal else Garis, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    )
}