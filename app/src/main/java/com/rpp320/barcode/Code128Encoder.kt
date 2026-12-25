package com.rpp320.barcode

/**
 * Pure Kotlin ISO/IEC 15417 Code-128 encoder (zero external dependencies).
 * Automatically uses Code 128 Subset C for even-length numeric data (2 digits per symbol)
 * and Code 128 Subset B as fallback for general ASCII strings.
 */
object Code128Encoder {

    // Packed bar/space widths for Code 128 symbols 0..106.
    // Symbols 0..105 have 6 elements totaling 11 modules; Stop (106) has 7 elements totaling 13 modules.
    private val PATTERNS = arrayOf(
        "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312",
        "132212", "221213", "221312", "231212", "112232", "122132", "122231", "113222",
        "123122", "123221", "223211", "221132", "221231", "213212", "223112", "312131",
        "311222", "321122", "321221", "312212", "322112", "322211", "212123", "212321",
        "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
        "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121",
        "313121", "211331", "231131", "213113", "213311", "213131", "311123", "311321",
        "331121", "312113", "312311", "332111", "314111", "221411", "431111", "111224",
        "111422", "121124", "121421", "141122", "141221", "112214", "112412", "122114",
        "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
        "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112",
        "421211", "212141", "214121", "412121", "111143", "111341", "131141", "114113",
        "114311", "411113", "411311", "113141", "114131", "311141", "411131",
        "211412", // 103: START A
        "211214", // 104: START B
        "211232", // 105: START C
        "2331112" // 106: STOP (13 modules)
    )

    private const val START_B = 104
    private const val START_C = 105
    private const val CODE_B = 100
    private const val STOP = 106

    /**
     * Encodes [data] into a 1D boolean module array (`true` = black bar, `false` = white space).
     */
    fun encode(data: String): BooleanArray {
        require(data.isNotEmpty()) { "Barcode data cannot be empty" }
        val symbols = buildSymbolValues(data)

        var checksum = symbols[0]
        for (i in 1 until symbols.size) {
            checksum += symbols[i] * i
        }
        val fullSymbols = IntArray(symbols.size + 2)
        for (i in symbols.indices) fullSymbols[i] = symbols[i]
        fullSymbols[symbols.size] = checksum % 103
        fullSymbols[symbols.size + 1] = STOP

        val totalModules = (fullSymbols.size - 1) * 11 + 13
        val modules = BooleanArray(totalModules)
        var pos = 0
        for (sym in fullSymbols) {
            val pat = PATTERNS[sym]
            var isBar = true
            for (ch in pat) {
                val width = ch - '0'
                if (isBar) {
                    for (k in 0 until width) {
                        modules[pos + k] = true
                    }
                }
                pos += width
                isBar = !isBar
            }
        }
        return modules
    }

    /**
     * Returns the exact module count of [data] in Code 128 without allocating a bitmap.
     */
    fun moduleCount(data: String): Int {
        val symbols = buildSymbolValues(data)
        return (symbols.size + 1) * 11 + 13
    }

    private fun buildSymbolValues(data: String): IntArray {
        val allDigits = data.all { it in '0'..'9' }
        if (allDigits && data.length >= 4) {
            val list = ArrayList<Int>(data.length / 2 + 3)
            list.add(START_C)
            var i = 0
            while (i + 1 < data.length) {
                val pair = (data[i] - '0') * 10 + (data[i + 1] - '0')
                list.add(pair)
                i += 2
            }
            if (i < data.length) {
                // Odd trailing digit: switch to Code B for final digit
                list.add(CODE_B)
                list.add(data[i].code - 32)
            }
            return list.toIntArray()
        }

        val list = IntArray(data.length + 1)
        list[0] = START_B
        for (idx in data.indices) {
            val code = data[idx].code
            require(code in 32..126) { "Unsupported ASCII char in Code 128: ${data[idx]}" }
            list[idx + 1] = code - 32
        }
        return list
    }
}
