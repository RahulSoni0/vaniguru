package com.vaniguru.app.data.ncert

/**
 * Hand-builds `matchinfo(chunks_fts, 'pcnalx')` blobs for tests, exactly as SQLite lays them
 * out on Android: unsigned 32-bit integers, little-endian, in the order
 * `p, c, n, a[c], l[c], x[3 · c · p]`.
 */
internal object MatchInfoBlob {

    /** `x` of one phrase in one column: hits in this row, hits in all rows, rows with a hit. */
    class Hits(val inRow: Int, val inAllRows: Int, val rows: Int)

    val NONE = Hits(0, 0, 0)

    /** One phrase over the three columns of `chunks_fts(text, chapter_title, subject)`. */
    fun phrase(text: Hits = NONE, title: Hits = NONE, subject: Hits = NONE): List<Hits> =
        listOf(text, title, subject)

    /**
     * @param rows `n`, the number of rows in the table.
     * @param average `a`, average token count of text, chapter_title and subject.
     * @param length `l`, token count of the three columns in this row.
     */
    fun of(rows: Int, average: List<Int>, length: List<Int>, vararg phrases: List<Hits>): ByteArray {
        require(average.size == length.size) { "a and l need one value per column" }
        val columns = average.size
        val values = ArrayList<Int>()
        values += phrases.size
        values += columns
        values += rows
        values += average
        values += length
        for (phrase in phrases) {
            require(phrase.size == columns) { "one Hits per column" }
            for (hits in phrase) {
                values += hits.inRow
                values += hits.inAllRows
                values += hits.rows
            }
        }
        return ints(values)
    }

    fun ints(values: List<Int>): ByteArray {
        val blob = ByteArray(values.size * 4)
        values.forEachIndexed { index, value ->
            blob[index * 4] = value.toByte()
            blob[index * 4 + 1] = (value ushr 8).toByte()
            blob[index * 4 + 2] = (value ushr 16).toByte()
            blob[index * 4 + 3] = (value ushr 24).toByte()
        }
        return blob
    }
}
