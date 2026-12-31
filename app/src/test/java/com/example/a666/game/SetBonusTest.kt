package com.example.a666.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 套装档位规则：2/4/6/8/10 件五档，史诗是基数（攻 10% / 血 12% / 暴击 6 / 攻速 5% / 吸血 5%），
 * 传奇每档 +5，远古每档 +10；攻速仍吃 3.00/s 封顶，吸血按实际伤害回血。
 */
class SetBonusTest {

    private fun gear(slot: Slot, set: String?, atk: Int = 10, spd: Double = 0.0) = Gear(
        id = "t-${slot.name}-${set ?: "none"}",
        slot = slot,
        quality = if (set != null) Quality.GREEN else Quality.GRAY,
        name = "测试",
        atk = atk,
        hp = 10,
        def = 0,
        crit = 0.0,
        spd = spd,
        set = set
    )

    private fun setPieces(set: String, n: Int, atk: Int = 10, spd: Double = 0.0): List<Gear> =
        Slot.values().take(n).map { gear(it, set, atk, spd) }

    @Test
    fun thresholdsUnlockCumulatively() {
        // 1 件还差档：没有加成
        assertEquals(SetBonus(), Stats.setBonusOf("史诗套装", 1))
        assertEquals(SetBonus(), Stats.setBonusOf("史诗套装", 0))

        // 2 件：只解锁攻 +10%
        assertEquals(SetBonus(atk = 0.10), Stats.setBonusOf("史诗套装", 2))
        // 3 件与 2 件相同（下一档是 4 件）
        assertEquals(SetBonus(atk = 0.10), Stats.setBonusOf("史诗套装", 3))
        // 4 件：攻 +10%、血 +12%
        assertEquals(SetBonus(atk = 0.10, hp = 0.12), Stats.setBonusOf("史诗套装", 4))
        // 6 件：再加暴击 +6
        assertEquals(SetBonus(atk = 0.10, hp = 0.12, crit = 6.0), Stats.setBonusOf("史诗套装", 6))
        // 8 件：再加攻速 +5%
        assertEquals(SetBonus(atk = 0.10, hp = 0.12, crit = 6.0, spd = 5.0), Stats.setBonusOf("史诗套装", 8))
        // 10 件：五档全拿（吸血 +5%）
        assertEquals(
            SetBonus(atk = 0.10, hp = 0.12, crit = 6.0, spd = 5.0, lifesteal = 0.05),
            Stats.setBonusOf("史诗套装", 10)
        )
    }

    @Test
    fun tierBumpsEscalateByFive() {
        // 传奇：每档 +5 → 攻 15% / 血 17% / 暴击 11 / 攻速 10% / 吸血 10%
        assertEquals(
            SetBonus(atk = 0.15, hp = 0.17, crit = 11.0, spd = 10.0, lifesteal = 0.10),
            Stats.setBonusOf("传奇套装", 10)
        )
        // 远古：每档 +10 → 攻 20% / 血 22% / 暴击 16 / 攻速 15% / 吸血 15%
        assertEquals(
            SetBonus(atk = 0.20, hp = 0.22, crit = 16.0, spd = 15.0, lifesteal = 0.15),
            Stats.setBonusOf("远古套装", 10)
        )
        // 单档同样吃档位：传奇 8 件只给攻速 10%
        assertEquals(SetBonus(atk = 0.15, hp = 0.17, crit = 11.0, spd = 10.0), Stats.setBonusOf("传奇套装", 8))
        // 非套装件不产生档位
        assertEquals(SetBonus(), Stats.setBonusOf(null, 18))
    }

    @Test
    fun panelAppliesSetSpdAndLifesteal() {
        val p8 = Stats.panel(1, setPieces("史诗套装", 8), 0)
        assertEquals(1.05, p8.spd, 1e-9)              // 8 件：攻速 1.0 → 1.05
        assertEquals(0.0, p8.lifesteal, 1e-9)         // 还没到 10 件，没有吸血

        val p10 = Stats.panel(1, setPieces("史诗套装", 10), 0)
        assertEquals(1.05, p10.spd, 1e-9)
        assertEquals(0.05, p10.lifesteal, 1e-9)       // 10 件：吸血 5%

        // 档位差：传奇 8 件 +10% 攻速、远古 8 件 +15% 攻速
        assertEquals(1.10, Stats.panel(1, setPieces("传奇套装", 8), 0).spd, 1e-9)
        assertEquals(1.15, Stats.panel(1, setPieces("远古套装", 8), 0).spd, 1e-9)
        // 9 件仍没有吸血；10 件传奇 = 10%
        assertEquals(0.0, Stats.panel(1, setPieces("传奇套装", 9), 0).lifesteal, 1e-9)
        assertEquals(0.10, Stats.panel(1, setPieces("传奇套装", 10), 0).lifesteal, 1e-9)
        assertEquals(0.15, Stats.panel(1, setPieces("远古套装", 10), 0).lifesteal, 1e-9)
    }

    @Test
    fun setSpdStillCappedAtThree() {
        // 装备攻速 250% + 远古 8 件 15% = 3.65，封顶 3.00/s 不变
        val list = setPieces("远古套装", 8) + gear(Slot.SOCKS, null, spd = 250.0)
        val p = Stats.panel(1, list, 0)
        assertEquals(3.0, p.spd, 1e-9)
    }

    @Test
    fun setCountsOnlyCountEquippedPieces() {
        val list = setPieces("史诗套装", 2) + setPieces("传奇套装", 1) // 第二套复用 Slot 0，仅用于验计数规则
        val c = Stats.setCounts(list)
        assertEquals(2, c["史诗套装"])
        assertEquals(1, c["传奇套装"])
        assertEquals(2, c.size)
        assertTrue(Stats.setCounts(Slot.values().take(3).map { gear(it, null) }).isEmpty())
    }

    @Test
    fun combatPowerRejectsSwapThatBreaksTwoPieceSet() {
        // 身上 2 件史诗套装（各攻 100）：有攻 +10% 的 2 件档
        val equipped = listOf(gear(Slot.MAIN, "史诗套装", atk = 100), gear(Slot.OFF, "史诗套装", atk = 100))
        val now = Stats.panel(1, equipped, 0)
        // 候选：单件攻 110（单件评分 330 > 300，旧规则会换），但会把 2 件套拆掉
        val candidate = gear(Slot.OFF, null, atk = 110)
        val after = Stats.panel(1, listOf(equipped[0], candidate), 0)
        assertTrue(candidate.score() > equipped[1].score())
        assertTrue(Stats.combatPower(after) < Stats.combatPower(now))

        // 候选足够强（攻 130 → 拆套后仍更强）时照常换
        val strong = gear(Slot.OFF, null, atk = 130)
        val afterStrong = Stats.panel(1, listOf(equipped[0], strong), 0)
        assertTrue(Stats.combatPower(afterStrong) > Stats.combatPower(now))
    }

    @Test
    fun combatPowerValuesSpdCritAndLifesteal() {
        val base = Panel(atk = 100.0, hp = 1000.0, def = 10.0, crit = 5.0, spd = 1.0, setBonus = 0.0)
        val faster = base.copy(spd = 1.5)
        val critter = base.copy(crit = 30.0)
        val leech = base.copy(lifesteal = 0.05)
        assertTrue(Stats.combatPower(faster) > Stats.combatPower(base))
        assertTrue(Stats.combatPower(critter) > Stats.combatPower(base))
        assertTrue(Stats.combatPower(leech) > Stats.combatPower(base))
        // 同面板与旧战力指数（1 : 0.20 : 1.5）对齐：无暴击/攻速/吸血加成时相等
        val plain = base.copy(crit = 0.0)
        assertEquals(100.0 + 0.20 * 1000.0 + 1.5 * 10.0, Stats.combatPower(plain), 1e-9)
    }
}
