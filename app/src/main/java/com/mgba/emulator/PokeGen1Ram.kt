package com.mgba.emulator

/**
 * 第 1 世代のライブ RAM スナップショットのパーサ。純粋 Kotlin・Android 非依存。
 *
 * 入力 ram は GB アドレス空間そのままの添字（アドレス D163 なら ram[0xD163]）で渡す。
 * 形式は調査文書 ~/workspace/.mgba-poke/research/gen1-ram-layouts.md §0：
 * - リスト形式：count、(id, 個数)×count、終端 0xFF
 * - 手持ち：count、種族リスト（count 個＋終端 0xFF）、44 バイト構造体×count
 *   （種族 +0x00、わざ +0x08..+0x0B）
 * - ボックス一覧：count、種族リスト（count 個＋終端 0xFF）
 * 不正・切断データは推測で埋めず、必ず明示的な失敗を返す。
 */

data class Gen1BagItem(val itemId: Int, val quantity: Int)

data class Gen1PartyMon(
    /** 種族リスト側の種族バイト */
    val species: Int,
    /** 構造体 +0x00 の種族バイト */
    val structSpecies: Int,
    /** わざ 1–4（構造体 +0x08..+0x0B） */
    val moves: List<Int>
)

sealed class Gen1RamResult<out T> {
    data class Success<T>(val value: T) : Gen1RamResult<T>()
    data class Failure(val reason: String) : Gen1RamResult<Nothing>()
    /** その版では出典が無く、解析自体が提供できない */
    data class Unsupported(val what: String) : Gen1RamResult<Nothing>()
}

object PokeGen1Ram {

    private fun byteAt(ram: ByteArray, addr: Int): Int? =
        if (addr in ram.indices) ram[addr].toInt() and 0xFF else null

    /** かばんリスト（id＋個数のペアを順序どおり） */
    fun parseBag(ram: ByteArray, layout: Gen1Layout): Gen1RamResult<List<Gen1BagItem>> {
        val count = byteAt(ram, layout.bagCountAddr)
            ?: return Gen1RamResult.Failure("ram_too_small_for_bag_count")
        if (count > layout.bagCapacity) {
            return Gen1RamResult.Failure("bag_count_over_capacity:$count")
        }
        val out = ArrayList<Gen1BagItem>(count)
        for (i in 0 until count) {
            val id = byteAt(ram, layout.bagItemsAddr + i * 2)
                ?: return Gen1RamResult.Failure("ram_too_small_for_bag_items")
            val qty = byteAt(ram, layout.bagItemsAddr + i * 2 + 1)
                ?: return Gen1RamResult.Failure("ram_too_small_for_bag_items")
            out.add(Gen1BagItem(id, qty))
        }
        val term = byteAt(ram, layout.bagItemsAddr + count * 2)
            ?: return Gen1RamResult.Failure("ram_too_small_for_bag_terminator")
        if (term != 0xFF) return Gen1RamResult.Failure("bag_terminator_not_ff")
        return Gen1RamResult.Success(out)
    }

    /** 手持ち（種族＋わざ） */
    fun parseParty(ram: ByteArray, layout: Gen1Layout): Gen1RamResult<List<Gen1PartyMon>> {
        val count = byteAt(ram, layout.partyCountAddr)
            ?: return Gen1RamResult.Failure("ram_too_small_for_party_count")
        if (count > layout.partyCapacity) {
            return Gen1RamResult.Failure("party_count_over_capacity:$count")
        }
        val speciesList = ArrayList<Int>(count)
        for (i in 0 until count) {
            val s = byteAt(ram, layout.partySpeciesAddr + i)
                ?: return Gen1RamResult.Failure("ram_too_small_for_party_species")
            speciesList.add(s)
        }
        val term = byteAt(ram, layout.partySpeciesAddr + count)
            ?: return Gen1RamResult.Failure("ram_too_small_for_party_terminator")
        if (term != 0xFF) return Gen1RamResult.Failure("party_species_terminator_not_ff")
        val out = ArrayList<Gen1PartyMon>(count)
        for (i in 0 until count) {
            val base = layout.partyStructsAddr + i * layout.partyStructSize
            val structSpecies = byteAt(ram, base)
                ?: return Gen1RamResult.Failure("ram_too_small_for_party_structs")
            val moves = ArrayList<Int>(4)
            for (j in 0 until 4) {
                val mv = byteAt(ram, base + layout.movesOffset + j)
                    ?: return Gen1RamResult.Failure("ram_too_small_for_party_moves")
                moves.add(mv)
            }
            out.add(Gen1PartyMon(speciesList[i], structSpecies, moves))
        }
        return Gen1RamResult.Success(out)
    }

    /**
     * 現在のボックスの種族一覧。その版でボックス種族リストのアドレスが無い場合は
     * Unsupported。JP ピカチュウ／EN Yellow は 2026-12-14 の実測で、PAL は同日の
     * Safari ガイド言語別コード確認で、それぞれ基点が確定し対応済み。
     * ボックス個数だけなら parseBoxCount を使う。
     */
    fun parseBoxSpeciesList(ram: ByteArray, layout: Gen1Layout): Gen1RamResult<List<Int>> {
        val countAddr = layout.boxCountAddr
            ?: return Gen1RamResult.Unsupported("box_count")
        val speciesAddr = layout.boxSpeciesAddr
            ?: return Gen1RamResult.Unsupported("box_species_list")
        val count = byteAt(ram, countAddr)
            ?: return Gen1RamResult.Failure("ram_too_small_for_box_count")
        if (count > layout.boxCapacity) {
            return Gen1RamResult.Failure("box_count_over_capacity:$count")
        }
        val out = ArrayList<Int>(count)
        for (i in 0 until count) {
            val s = byteAt(ram, speciesAddr + i)
                ?: return Gen1RamResult.Failure("ram_too_small_for_box_species")
            out.add(s)
        }
        val term = byteAt(ram, speciesAddr + count)
            ?: return Gen1RamResult.Failure("ram_too_small_for_box_terminator")
        if (term != 0xFF) return Gen1RamResult.Failure("box_species_terminator_not_ff")
        return Gen1RamResult.Success(out)
    }

    /** 現在のボックスの個数だけ（種族リストの分割が出典に無い版でも使える） */
    fun parseBoxCount(ram: ByteArray, layout: Gen1Layout): Gen1RamResult<Int> {
        val countAddr = layout.boxCountAddr
            ?: return Gen1RamResult.Unsupported("box_count")
        val count = byteAt(ram, countAddr)
            ?: return Gen1RamResult.Failure("ram_too_small_for_box_count")
        if (count > layout.boxCapacity) {
            return Gen1RamResult.Failure("box_count_over_capacity:$count")
        }
        return Gen1RamResult.Success(count)
    }
}
