package com.example.jsonkatalog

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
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
//  ALAMAT SERVER (Mock API di mockapi.io)
//  >>> WAJIB DIGANTI: tempel alamat endpoint resource "produk" milik kamu.
//  Bentuknya:  https://xxxxxxxx.mockapi.io/api/v1/produk
// =====================================================================
private const val URL_API = "https://6b2355f43f297a0c915212b6.mockapi.io/produk"

private fun urlBelumDiisi() = URL_API.contains("GANTI")

// =====================================================================
//  1) MODEL DATA
// =====================================================================
private data class Produk(
    val id: Int,                     // id dari server (dibuat otomatis oleh Mock API)
    val nama: String,
    val kategori: String,
    val harga: Long,
    val stok: Int,
    val deskripsi: String,
    val tag: String,
    val favorit: Boolean = false     // hanya ada di penyimpanan HP, tidak dikirim ke server
)

private enum class Sumber { BELUM, SERVER, LOKAL }

// Galat khusus: server membalas dengan kode selain 2xx (misalnya 404)
private class GalatServer(val kode: Int) : IOException("Server membalas kode $kode")

// =====================================================================
//  2) PERMINTAAN ASINKRON (REST): GET = ambil, POST = tambah, PUT = ubah, DELETE = hapus
//     Fungsi ini TIDAK boleh jalan di main thread. Ia dipanggil lewat
//     withContext(Dispatchers.IO) supaya tampilan tidak membeku.
// =====================================================================
private fun panggilServer(metode: String, alamat: String, isi: String? = null): String {
    val koneksi = URL(alamat).openConnection() as HttpURLConnection
    try {
        koneksi.requestMethod = metode
        koneksi.connectTimeout = 10_000
        koneksi.readTimeout = 10_000
        koneksi.setRequestProperty("Accept", "application/json")
        if (isi != null) {
            // POST / PUT: kirim data berbentuk JSON ke server
            koneksi.doOutput = true
            koneksi.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            koneksi.outputStream.use { it.write(isi.toByteArray(Charsets.UTF_8)) }
        }
        val kode = koneksi.responseCode
        if (kode !in 200..299) throw GalatServer(kode)
        return koneksi.inputStream.bufferedReader().use { it.readText() }
    } finally {
        koneksi.disconnect()
    }
}

// Objek Produk -> teks JSON (untuk dikirim ke server)
private fun keJson(p: Produk): String = JSONObject().apply {
    put("nama", p.nama)
    put("kategori", p.kategori)
    put("harga", p.harga)
    put("stok", p.stok)
    put("deskripsi", p.deskripsi)
    put("tag", p.tag)
}.toString()

// =====================================================================
//  3) PARSING JSON: mengubah teks JSON dari server menjadi objek Produk
//     Daftar dari Mock API berbentuk larik:  [ { "id":"1", "nama":"Laptop", ... }, { ... } ]
// =====================================================================
private fun parseObjek(o: JSONObject): Produk? {
    val nama = o.optString("nama", "")
    val id = o.opt("id")?.toString()?.toIntOrNull()
    if (nama.isEmpty() || id == null) return null            // data yang tidak lengkap dilewati

    // "tag" boleh berupa teks atau larik
    val nilaiTag = o.opt("tag")
    val tag = when {
        nilaiTag == null || nilaiTag == JSONObject.NULL -> ""
        nilaiTag is JSONArray -> (0 until nilaiTag.length()).joinToString(", ") { nilaiTag.getString(it) }
        else -> nilaiTag.toString()
    }
    return Produk(
        id = id,
        nama = nama,
        kategori = o.optString("kategori", ""),
        harga = o.optLong("harga", 0L),
        stok = o.optInt("stok", 0),
        deskripsi = o.optString("deskripsi", ""),
        tag = tag
    )
}

private fun parseDaftar(json: String): List<Produk> {
    val teks = json.trim()
    val larik = if (teks.startsWith("[")) JSONArray(teks) else JSONObject(teks).getJSONArray("produk")
    val hasil = mutableListOf<Produk>()
    for (i in 0 until larik.length()) {                      // larik -> objek, satu per satu
        val p = parseObjek(larik.getJSONObject(i))
        if (p != null) hasil.add(p)
    }
    return hasil
}

private fun pesanGalat(e: Exception): String = when (e) {
    is JSONException -> "Format data dari server tidak sesuai."
    is GalatServer -> "Server membalas kode ${e.kode}. Periksa alamat URL_API."
    else -> "Tidak bisa terhubung ke server. Periksa internet."
}

// =====================================================================
//  4) PENYIMPANAN DATA: database lokal SQLite
//     Salinan data server disimpan di HP, sehingga tetap bisa dilihat saat offline.
//     Kolom "favorit" hanya ada di database HP.
// =====================================================================
private class ProdukDb(context: Context) : SQLiteOpenHelper(context, "produk.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE produk (
                id INTEGER PRIMARY KEY,
                nama TEXT, kategori TEXT, harga INTEGER, stok INTEGER,
                deskripsi TEXT, tag TEXT,
                favorit INTEGER NOT NULL DEFAULT 0
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS produk")
        onCreate(db)
    }

    // Tambah atau perbarui satu produk. Status favorit TIDAK ditimpa.
    private fun upsert(db: SQLiteDatabase, p: Produk) {
        val v = ContentValues().apply {
            put("nama", p.nama)
            put("kategori", p.kategori)
            put("harga", p.harga)
            put("stok", p.stok)
            put("deskripsi", p.deskripsi)
            put("tag", p.tag)
        }
        val diperbarui = db.update("produk", v, "id = ?", arrayOf(p.id.toString()))
        if (diperbarui == 0) {
            v.put("id", p.id)
            v.put("favorit", 0)
            db.insert("produk", null, v)
        }
    }

    // Cerminkan isi server: perbarui, tambah yang baru, buang yang sudah tidak ada di server
    fun gantiSemuaDariServer(daftar: List<Produk>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (p in daftar) upsert(db, p)
            if (daftar.isEmpty()) {
                db.delete("produk", null, null)
            } else {
                val idServer = daftar.joinToString(",") { it.id.toString() }
                db.delete("produk", "id NOT IN ($idServer)", null)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun simpanSatu(p: Produk) {
        upsert(writableDatabase, p)
    }

    fun semua(): List<Produk> {
        val hasil = mutableListOf<Produk>()
        readableDatabase.rawQuery(
            "SELECT id, nama, kategori, harga, stok, deskripsi, tag, favorit FROM produk ORDER BY id",
            null
        ).use { c ->
            while (c.moveToNext()) {
                hasil.add(
                    Produk(
                        id = c.getInt(0),
                        nama = c.getString(1) ?: "",
                        kategori = c.getString(2) ?: "",
                        harga = c.getLong(3),
                        stok = c.getInt(4),
                        deskripsi = c.getString(5) ?: "",
                        tag = c.getString(6) ?: "",
                        favorit = c.getInt(7) == 1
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

    fun hapus(id: Int) {
        writableDatabase.delete("produk", "id = ?", arrayOf(id.toString()))
    }
}

private fun rupiah(angka: Long): String = "Rp " + NumberFormat.getInstance(Locale("id", "ID")).format(angka)

// =====================================================================
//  DATA AWAL: dipakai sekali untuk mengisi server yang masih kosong (tombol "Isi data awal")
// =====================================================================
private fun awal(nama: String, kategori: String, harga: Long, stok: Int, deskripsi: String, tag: String) =
    Produk(0, nama, kategori, harga, stok, deskripsi, tag)

private val dataAwal = listOf(
    awal("Laptop", "Elektronik", 8500000, 12, "Komputer jinjing untuk bekerja, belajar, dan mendesain.", "komputer, kerja"),
    awal("Tumbler", "Perlengkapan Harian", 85000, 60, "Botol minum yang menjaga suhu minuman tetap stabil.", "minuman, harian"),
    awal("Handphone", "Elektronik", 3200000, 25, "Telepon pintar untuk berkomunikasi, memotret, dan menjalankan aplikasi.", "telepon, gawai"),
    awal("Topi", "Pakaian", 50000, 80, "Penutup kepala yang melindungi dari sinar matahari.", "kepala, busana"),
    awal("Jaket", "Pakaian", 220000, 40, "Pakaian luar penahan dingin dan angin.", "hangat, busana"),
    awal("Kabel Data", "Elektronik", 35000, 150, "Kabel untuk mengisi daya dan memindahkan data.", "pengisi daya, aksesori"),
    awal("Sepatu", "Pakaian", 350000, 35, "Alas kaki untuk beraktivitas sehari-hari.", "alas kaki, busana"),
    awal("Mouse", "Elektronik", 120000, 70, "Perangkat penunjuk untuk mengendalikan kursor di komputer.", "komputer, aksesori"),
    awal("Keyboard", "Elektronik", 250000, 45, "Papan ketik untuk mengetik di komputer.", "komputer, aksesori"),
    awal("Baju", "Pakaian", 90000, 100, "Pakaian atasan untuk dipakai sehari-hari.", "harian, busana"),
    awal("Kemeja", "Pakaian", 150000, 55, "Pakaian atasan berkerah untuk acara resmi maupun santai.", "resmi, busana"),
    awal("Raket", "Olahraga", 180000, 30, "Alat pemukul untuk bermain bulu tangkis.", "bulu tangkis, olahraga"),
    awal("Kacamata", "Aksesori", 300000, 28, "Alat bantu penglihatan sekaligus pelindung mata.", "mata, aksesori"),
    awal("Tas", "Aksesori", 200000, 50, "Tempat membawa buku, laptop, dan barang pribadi.", "bawaan, sekolah"),
    awal("Pensil", "Alat Tulis", 3000, 500, "Alat tulis berujung grafit yang bisa dihapus.", "menulis, sekolah"),
    awal("Pulpen", "Alat Tulis", 5000, 400, "Alat tulis bertinta untuk menulis di kertas.", "menulis, sekolah"),
    awal("Penghapus", "Alat Tulis", 2000, 300, "Karet untuk menghapus tulisan pensil.", "menulis, sekolah"),
    awal("Parfum", "Perawatan Diri", 180000, 40, "Cairan beraroma untuk memberi wangi pada tubuh dan pakaian.", "wangi, perawatan"),
    awal("Headset", "Elektronik", 150000, 65, "Perangkat telinga berpengeras suara dan mikrofon.", "audio, aksesori"),
    awal("Dompet", "Aksesori", 120000, 60, "Tempat menyimpan uang, kartu, dan identitas.", "uang, aksesori"),
    awal("Buku", "Alat Tulis", 45000, 200, "Lembaran kertas berjilid untuk menulis atau membaca.", "membaca, sekolah"),
    awal("Powerbank", "Elektronik", 200000, 75, "Baterai cadangan untuk mengisi daya perangkat saat bepergian.", "baterai, pengisi daya"),
    awal("Sunscreen", "Perawatan Diri", 85000, 90, "Krim pelindung kulit dari sinar ultraviolet matahari.", "kulit, perawatan"),
    awal("Televisi", "Elektronik", 2800000, 10, "Layar untuk menonton siaran dan video.", "hiburan, rumah"),
    awal("Lanyard", "Aksesori", 15000, 250, "Tali gantungan untuk kartu identitas atau kunci.", "tali, aksesori"),
    awal("Bola Basket", "Olahraga", 250000, 25, "Bola untuk permainan bola basket.", "basket, olahraga"),
    awal("Cangkul", "Perkakas", 95000, 20, "Alat untuk menggali dan mengolah tanah.", "pertanian, tanah"),
    awal("Sekop", "Perkakas", 70000, 22, "Alat untuk menyendok dan memindahkan tanah atau pasir.", "pertanian, tanah"),
    awal("Cincin", "Perhiasan", 450000, 15, "Perhiasan berbentuk lingkaran yang dikenakan di jari.", "jari, perhiasan"),
    awal("Gelang", "Perhiasan", 350000, 18, "Perhiasan yang dikenakan di pergelangan tangan.", "tangan, perhiasan"),
    awal("Kalung", "Perhiasan", 500000, 14, "Perhiasan yang dikenakan di leher.", "leher, perhiasan"),
    awal("Jam Tangan", "Aksesori", 650000, 20, "Penunjuk waktu yang dikenakan di pergelangan tangan.", "waktu, aksesori"),
    awal("Masker", "Kesehatan", 25000, 300, "Penutup hidung dan mulut untuk melindungi dari debu dan kuman.", "kesehatan, pelindung"),
    awal("Helm", "Perlengkapan Berkendara", 280000, 32, "Pelindung kepala saat berkendara.", "keselamatan, kendaraan"),
    awal("Kunci", "Perkakas", 40000, 50, "Alat untuk membuka atau mengunci.", "keamanan, perkakas")
)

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
//  5) TAMPILAN DATA: layar utama
//     Alur: tampilkan data HP -> ambil dari server -> simpan di HP -> tampilkan
//     Tambah / ubah / hapus: kirim ke server dulu, kalau berhasil baru disimpan di HP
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
    var tampilForm by remember { mutableStateOf(false) }
    var sedangEdit by remember { mutableStateOf<Produk?>(null) }
    var akanHapus by remember { mutableStateOf<Produk?>(null) }

    // Langkah inti: GET dari server -> parsing JSON -> simpan di database HP -> baca ulang -> tampilkan
    suspend fun ambilDanSimpan() {
        val json = withContext(Dispatchers.IO) { panggilServer("GET", URL_API) }
        val hasil = parseDaftar(json)
        withContext(Dispatchers.IO) { db.gantiSemuaDariServer(hasil) }
        daftar = withContext(Dispatchers.IO) { db.semua() }
        sumber = Sumber.SERVER
        pesan = "Berhasil memuat ${hasil.size} produk dari server dan menyimpannya di HP."
    }

    fun cekUrl(): Boolean {
        if (urlBelumDiisi()) {
            pesan = "Alamat server belum diisi. Isi URL_API di kode dengan alamat Mock API kamu."
            return false
        }
        return true
    }

    fun muatDariServer() {
        scope.launch {
            if (!cekUrl()) return@launch
            memuat = true
            pesan = ""
            try {
                ambilDanSimpan()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sumber = if (daftar.isEmpty()) Sumber.BELUM else Sumber.LOKAL
                pesan = pesanGalat(e) + " Menampilkan data yang tersimpan di HP."
            } finally {
                memuat = false
            }
        }
    }

    // CREATE (POST) dan UPDATE (PUT)
    fun simpanKeServer(awalan: Produk?, nama: String, kategori: String, harga: Long, stok: Int, deskripsi: String) {
        scope.launch {
            if (!cekUrl()) return@launch
            memuat = true
            pesan = if (awalan == null) "Mengirim produk baru ke server..." else "Menyimpan perubahan ke server..."
            try {
                val dikirim = Produk(
                    id = awalan?.id ?: 0, nama = nama, kategori = kategori, harga = harga,
                    stok = stok, deskripsi = deskripsi, tag = awalan?.tag ?: ""
                )
                val balasan = withContext(Dispatchers.IO) {
                    if (awalan == null) panggilServer("POST", URL_API, keJson(dikirim))
                    else panggilServer("PUT", "$URL_API/${awalan.id}", keJson(dikirim))
                }
                // server membalas dengan data yang tersimpan (lengkap dengan id)
                val tersimpan = parseObjek(JSONObject(balasan)) ?: throw JSONException("Balasan server tidak sesuai")
                withContext(Dispatchers.IO) { db.simpanSatu(tersimpan) }
                daftar = withContext(Dispatchers.IO) { db.semua() }
                pesan = if (awalan == null) "Produk \"$nama\" berhasil ditambahkan ke server."
                else "Produk \"$nama\" berhasil diperbarui di server."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pesan = "Gagal mengirim ke server. " + pesanGalat(e) + " Data tidak disimpan."
            } finally {
                memuat = false
            }
        }
    }

    // DELETE
    fun hapusDariServer(p: Produk) {
        scope.launch {
            if (!cekUrl()) return@launch
            memuat = true
            pesan = "Menghapus \"${p.nama}\" dari server..."
            try {
                try {
                    withContext(Dispatchers.IO) { panggilServer("DELETE", "$URL_API/${p.id}") }
                } catch (e: GalatServer) {
                    if (e.kode != 404) throw e     // 404 = sudah tidak ada di server, tetap hapus di HP
                }
                withContext(Dispatchers.IO) { db.hapus(p.id) }
                daftar = withContext(Dispatchers.IO) { db.semua() }
                pesan = "Produk \"${p.nama}\" dihapus dari server."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pesan = "Gagal menghapus. " + pesanGalat(e) + " Data tidak dihapus."
            } finally {
                memuat = false
            }
        }
    }

    // Mengisi server yang masih kosong dengan 35 produk awal (POST satu per satu)
    fun isiDataAwal() {
        scope.launch {
            if (!cekUrl()) return@launch
            memuat = true
            try {
                var terkirim = 0
                for (p in dataAwal) {
                    withContext(Dispatchers.IO) { panggilServer("POST", URL_API, keJson(p)) }
                    terkirim++
                    pesan = "Mengirim data awal ke server... $terkirim/${dataAwal.size}"
                }
                ambilDanSimpan()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pesan = "Gagal mengisi data awal. " + pesanGalat(e)
            } finally {
                memuat = false
            }
        }
    }

    fun ubahFavorit(p: Produk) {
        scope.launch {
            withContext(Dispatchers.IO) { db.setFavorit(p.id, !p.favorit) }
            daftar = withContext(Dispatchers.IO) { db.semua() }
        }
    }

    // Saat aplikasi dibuka: tampilkan dulu data dari HP (cepat), lalu coba perbarui dari server
    LaunchedEffect(Unit) {
        daftar = withContext(Dispatchers.IO) { db.semua() }
        if (daftar.isNotEmpty()) sumber = Sumber.LOKAL
        muatDariServer()
    }

    // Pencarian + tab: menyaring daftar berdasarkan nama, kategori, atau tag
    val tampil = remember(daftar, cari, tabFavorit) {
        val q = cari.trim().lowercase()
        daftar
            .filter { !tabFavorit || it.favorit }
            .filter {
                q.isEmpty() ||
                        it.nama.lowercase().contains(q) ||
                        it.kategori.lowercase().contains(q) ||
                        it.tag.lowercase().contains(q)
            }
    }
    val jumlahFavorit = daftar.count { it.favorit }

    Scaffold(containerColor = Bg) { inner ->
        Column(
            Modifier
                .padding(inner)
                .fillMaxSize()
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(16.dp))
            Text("Katalog Produk", color = Ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("Data dari server (Mock API) berformat JSON", color = Abu, fontSize = 14.sp)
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
                label = { Text("Cari nama atau kategori") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${tampil.size} produk", color = Abu, fontSize = 14.sp)
                Button(
                    onClick = {
                        sedangEdit = null
                        tampilForm = true
                    },
                    enabled = !memuat
                ) { Text("+ Tambah Produk") }
            }
            Spacer(Modifier.height(10.dp))

            if (tampil.isEmpty() && !memuat) {
                Column(Modifier.padding(top = 16.dp)) {
                    Text(
                        when {
                            daftar.isEmpty() && sumber == Sumber.SERVER -> "Server masih kosong."
                            daftar.isEmpty() -> "Belum ada data. Pastikan internet aktif lalu ketuk \"Muat Ulang\"."
                            tabFavorit && cari.isBlank() -> "Belum ada produk favorit."
                            else -> "Tidak ada data yang cocok."
                        },
                        color = Abu
                    )
                    if (daftar.isEmpty() && sumber == Sumber.SERVER) {
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { isiDataAwal() }) { Text("Isi ${dataAwal.size} data awal ke server") }
                    }
                }
            }

            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(tampil, key = { it.id }) { p ->
                    ProdukCard(
                        p,
                        enabled = !memuat,
                        onClick = { detailId = p.id },
                        onFavorit = { ubahFavorit(p) },
                        onEdit = {
                            sedangEdit = p
                            tampilForm = true
                        },
                        onHapus = { akanHapus = p }
                    )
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
                    Text(detail.deskripsi.ifEmpty { "Tidak ada deskripsi." }, color = Ink, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    BarisInfo("Id server", detail.id.toString())
                    BarisInfo("Kategori", detail.kategori.ifEmpty { "-" })
                    BarisInfo("Harga", rupiah(detail.harga))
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

    // Dialog tambah / edit produk
    if (tampilForm) {
        FormProduk(
            awalan = sedangEdit,
            onSimpan = { nama, kategori, harga, stok, deskripsi ->
                simpanKeServer(sedangEdit, nama, kategori, harga, stok, deskripsi)
                tampilForm = false
                sedangEdit = null
            },
            onBatal = {
                tampilForm = false
                sedangEdit = null
            }
        )
    }

    // Dialog konfirmasi hapus
    akanHapus?.let { p ->
        AlertDialog(
            onDismissRequest = { akanHapus = null },
            title = { Text("Hapus produk?") },
            text = { Text("Produk \"${p.nama}\" akan dihapus dari server dan HP, dan tidak bisa dikembalikan.") },
            confirmButton = {
                TextButton(onClick = {
                    hapusDariServer(p)
                    akanHapus = null
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { akanHapus = null }) { Text("Batal") } }
        )
    }
}

// =====================================================================
//  FORM TAMBAH / EDIT PRODUK (dialog)
// =====================================================================
@Composable
private fun FormProduk(
    awalan: Produk?,
    onSimpan: (String, String, Long, Int, String) -> Unit,
    onBatal: () -> Unit
) {
    var nama by remember { mutableStateOf(awalan?.nama ?: "") }
    var kategori by remember { mutableStateOf(awalan?.kategori ?: "") }
    var harga by remember { mutableStateOf(awalan?.harga?.toString() ?: "") }
    var stok by remember { mutableStateOf(awalan?.stok?.toString() ?: "") }
    var deskripsi by remember { mutableStateOf(awalan?.deskripsi ?: "") }
    var salah by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    AlertDialog(
        onDismissRequest = onBatal,
        title = { Text(if (awalan == null) "Tambah Produk" else "Edit Produk") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                KolomIsi("Nama produk", nama, { nama = it }, salah["nama"])
                KolomIsi("Kategori", kategori, { kategori = it }, null)
                KolomIsi("Harga (Rp)", harga, { harga = it.filter { c -> c.isDigit() }.take(12) }, salah["harga"], angka = true)
                KolomIsi("Stok", stok, { stok = it.filter { c -> c.isDigit() }.take(6) }, null, angka = true)
                KolomIsi("Deskripsi", deskripsi, { deskripsi = it }, null, satuBaris = false)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val e = mutableMapOf<String, String>()
                if (nama.isBlank()) e["nama"] = "Nama wajib diisi"
                if (harga.isEmpty()) e["harga"] = "Harga wajib diisi"
                salah = e
                if (e.isEmpty()) {
                    onSimpan(
                        nama.trim(),
                        kategori.trim().ifEmpty { "Lainnya" },
                        harga.toLong(),
                        stok.toIntOrNull() ?: 0,
                        deskripsi.trim()
                    )
                }
            }) { Text("Simpan") }
        },
        dismissButton = { TextButton(onClick = onBatal) { Text("Batal") } }
    )
}

@Composable
private fun KolomIsi(
    label: String,
    nilai: String,
    saatUbah: (String) -> Unit,
    galat: String?,
    angka: Boolean = false,
    satuBaris: Boolean = true
) {
    OutlinedTextField(
        value = nilai,
        onValueChange = saatUbah,
        label = { Text(label) },
        isError = galat != null,
        supportingText = { if (galat != null) Text(galat) },
        keyboardOptions = KeyboardOptions(keyboardType = if (angka) KeyboardType.Number else KeyboardType.Text),
        singleLine = satuBaris,
        minLines = if (satuBaris) 1 else 2,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(6.dp))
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
        memuat -> "MEMPROSES"
        sumber == Sumber.SERVER -> "DATA DARI SERVER"
        sumber == Sumber.LOKAL -> "DATA TERSIMPAN DI HP"
        else -> "BELUM ADA DATA"
    }
    val isi = when {
        pesan.isNotEmpty() -> pesan
        memuat -> "Mengambil data dari server..."
        else -> "$jumlahLokal produk di database HP."
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .padding(14.dp)
    ) {
        Text(judul, color = fg, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 2.sp)
        Spacer(Modifier.height(2.dp))
        Text(isi, color = fg, fontSize = 13.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProdukCard(
    p: Produk,
    enabled: Boolean,
    onClick: () -> Unit,
    onFavorit: () -> Unit,
    onEdit: () -> Unit,
    onHapus: () -> Unit
) {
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
        Text(p.kategori.ifEmpty { "-" }, color = Abu, fontSize = 13.sp)
        Text("${rupiah(p.harga)}  ·  Stok ${p.stok}", color = Abu, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedButton(onClick = onFavorit) { Text(if (p.favorit) "Batal Favorit" else "+ Favorit") }
            OutlinedButton(onClick = onEdit, enabled = enabled) { Text("Edit") }
            OutlinedButton(onClick = onHapus, enabled = enabled) { Text("Hapus") }
        }
        Spacer(Modifier.height(6.dp))
        Text("Ketuk kartu untuk detail  ›", color = Teal, fontSize = 12.sp)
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