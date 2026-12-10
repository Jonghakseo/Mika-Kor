// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How cross-turn confirmation is phrased in each UI language (the phrasings are in [MemoryConfirmations]). Each sentence is followed by a Chinese gloss.
 * Both yes and no are judged through the real [UserUtterances.addPreviousConfirmation] and [containsMemoryQuote]: only when it is registered can a quote come from that confirmation.
 */
class MemoryConfirmationsTest {
    /** Whether the reply was registered when the user answered [text] last turn and the assistant said [proposal] the turn before. */
    private fun registered(text: String, proposal: String): Boolean {
        val said = UserUtterances().apply { addPreviousConfirmation(text, proposal, "succeeded"); add("记下来") }
        return said.containsMemoryQuote(text.trim())
    }

    private val ask = "要不要记住这个地址?" // The assistant's question, shared by all languages (with a question mark)

    /** Starts with yes and has no negation in the whole sentence: registered. */
    private fun yes(proposal: String = ask, vararg texts: String) = texts.forEach { assertTrue(it, registered(it, proposal)) }

    /** Plain statements, requests, questions: do not start with yes, not registered. */
    private fun notYes(proposal: String = ask, vararg texts: String) = texts.forEach {
        assertFalse("confirms: $it", MemoryConfirmations.confirms(it)); assertFalse("registered: $it", registered(it, proposal))
    }

    /** Has a negation, a correction or "not yet": not registered. */
    private fun no(vararg texts: String) = texts.forEach { assertTrue("negates: $it", MemoryConfirmations.negates(it)); assertFalse("registered: $it", registered(it, ask)) }

    /** Starts with yes, followed by a negation: not registered. */
    private fun mixed(proposal: String = ask, vararg texts: String) = texts.forEach {
        assertTrue("confirms: $it", MemoryConfirmations.confirms(it)); assertFalse("registered: $it", registered(it, proposal))
    }

    /** These sentences have no negation. */
    private fun clean(vararg texts: String) = texts.forEach { assertFalse("negates: $it", MemoryConfirmations.negates(it)) }

    private fun proposals(vararg texts: String) = texts.forEach { assertTrue("proposal: $it", MemoryConfirmations.isProposal(it)) }

    private fun notProposals(vararg texts: String) = texts.forEach { assertFalse("proposal: $it", MemoryConfirmations.isProposal(it)) }

    @Test fun languages() {
        assertEquals(listOf("zh-en", "zh-Hant", "ja", "ko", "ru", "es", "pt", "tr", "ar", "fa", "vi", "id"), MemoryConfirmations.languages)
    }

    // Chinese and English: the three regexes that used to be in UserUtterances are moved here unchanged, behavior unchanged
    @Test fun chineseAndEnglishUnchanged() {
        yes("我建议把这个地址记下来,你觉得怎么样?", "好的,记住吧", "嗯，好的，知微", "好的，我家住张江路100号", "可以")
        yes("Shall I remember your address?", "Sure", "Okay, got it", "Yes, please remember it")
        notYes("要不要记住这个地址?", "我家住张江路100号", "记住这个地址", "My address is Zhangjiang 100")
        no("不用了，谢谢", "好的，不过先别记", "Sure, but not the office one", "Stop")
        mixed("要不要记住这个地址?", "好的，不过先别记")
        proposals("我建议把这个地址记下来", "Shall I remember your address?", "I can remember it for you")
        notProposals("已为你保存地址。", "I have saved your address.")
    }

    @Test fun traditionalChinese() {
        val askHant = "我建議把這個地址記下來" // I suggest noting down this address (a suggestion without a question mark)
        yes(askHant, "好的，我住在張江路100號", "可以", "對，地址是張江路100號", "沒錯", "沒問題") // OK / sure / right / that's correct / no problem
        notYes(askHant, "我住在張江路100號", "記住這個地址") // I live at 100 Zhangjiang Road / remember this address
        no("不用了，謝謝", "別記這個", "還是不要記") // No need, thanks / don't remember this / better not remember it
        mixed(askHant, "好的，不過先不要記") // OK, but don't remember it yet
        clean("好的，我住在張江路100號")
        proposals("我建議把這個地址記下來", "要不要我記住這個地址", "需不需要記住", "我可以幫你記住") // I suggest... / should I remember... / does it need remembering / I can remember it for you
        notProposals("我已經記住這個地址了") // I have already remembered this address
    }

    @Test fun japanese() {
        val askJa = "住所を覚えておきましょうか。" // Shall I note down the address? (a question without a question mark)
        yes(askJa,
            "はい、住所は張江路100号です", // Yes, the address is 100 Zhangjiang Road
            "はい、お願いします", "はいお願いします", // Yes, please
            "ええ、そうです", // Yes, that's right
            "うん、覚えといて", // Yeah, keep it in mind for me
            "ぜひお願いします", // By all means, please
            "お願いします", // Please
            "いいですよ", // Sure, go ahead
            "わかりました", // Understood
            "あ、はい、それでお願いします", // Ah, yes, please go with that
        )
        notYes(askJa,
            "住所は張江路100号です", // The address is 100 Zhangjiang Road
            "覚えないでください", // Please don't remember it
            "いいです", // No thanks (may be a polite refusal)
            "それでいいですか？", // Is that OK?
            "覚えておいてください", // Please keep it in mind for me
        )
        no("いいえ、違います", // No, that's wrong
            "覚えないでください", // Please don't remember it
            "結構です", // No, thank you
            "要らない", // Not needed
            "やめてください", // Please stop
            "忘れてください", // Please forget it
        )
        mixed(askJa, "はい、でも住所は違います") // Yes, but the address is wrong
        clean("はい、それでいいですよ", // Yes, that's fine
            "はい、間違いないです。覚えてください", // Yes, that's correct. Please remember it
            "住所は間違いなく張江路100号です", // The address is definitely 100 Zhangjiang Road
        )
        proposals("住所を覚えておきましょうか。", "覚えておいたほうがいいですか？", "覚えておくことはできます。", "住所を覚えておきましょう。", "住所は張江路100号ですか？")
        notProposals("住所を覚えました。", "承知しました。", "わかりました。")
    }

    @Test fun korean() {
        val askKo = "주소를 기억해 둘까요?" // Shall I note down the address?
        yes(askKo,
            "네, 주소는 장강로 100호예요", // Yes, the address is 100 Zhangjiang Road
            "예, 기억해 주세요", // Yes, please remember it
            "좋아요", // Good
            "그래요, 기억해 주세요", // Sure, please remember it
            "부탁드려요", // Please
            "물론이죠", // Of course
            "맞아요, 장강로 100호 맞아요", // Right, it is 100 Zhangjiang Road
        )
        notYes(askKo, "주소는 장강로 100호예요", "기억해 주세요", "어? 뭐라고요?") // The address is 100 Zhangjiang Road / please remember it / what? What did you say?
        no("아니요, 아니에요", // No
            "하지 마세요", // Please don't
            "기억하지 마세요", // Please don't remember it
            "필요 없어요", // Not needed
            "그만둬요", // Forget it
            "아직은요", // Not yet
        )
        mixed(askKo, "네, 하지만 주소가 달라요") // Yes, but the address is different
        clean("네, 주소는 장강로 100호예요", "네, 잊지 마세요", "네, 그만큼은 기억해 주세요") // Yes, please don't forget / yes, please remember that much
        proposals("주소를 기억해 둘까요?", "제가 기억해 둘게요.", "기억해 두면 좋을 것 같아요.", "원하시면 기억해 드릴게요.")
        notProposals("주소를 기억해 두었어요.") // The address has already been remembered
    }

    @Test fun russian() {
        val askRu = "Могу запомнить ваш адрес." // I can remember your address (a suggestion without a question mark)
        yes(askRu,
            "Да, адрес — Чжанцзянлу 100", // Yes, the address is 100 Zhangjiang Road
            "Конечно", // Of course
            "Давайте", // Let's do it
            "Хорошо, запомните", // Fine, note it down
            "Согласен", // Agreed
            "Всё верно", // All correct
        )
        notYes(askRu, "Мой адрес Чжанцзянлу 100", "Запомните мой адрес", "Да ну тебя") // My address is 100 Zhangjiang Road / please remember my address / oh, come on
        no("Нет, не надо", // No, no need
            "Не сейчас", // Not now
            "Стой", // Wait
            "Забудь", // Forget it
            "Пока нет", // Not yet
            "Спасибо, не надо", // Thanks, no need
        )
        mixed(askRu, "Да, но адрес другой") // Yes, but the address is a different one
        clean("Да, адрес совпадает", "Да, конечно, запомните") // Yes, the address matches / yes, of course, note it down
        proposals("Могу запомнить ваш адрес.", "Хотите, я запомню адрес?", "Предлагаю сохранить адрес.", "Стоит ли запомнить адрес?", "Мне запомнить это?")
        notProposals("Я запомнил ваш адрес.", "Адрес сохранён.") // I have remembered your address / the address has been saved
    }

    @Test fun spanish() {
        val askEs = "Puedo recordar tu dirección." // I can remember your address (a suggestion without a question mark)
        yes(askEs,
            "Sí, vivo en la calle Zhangjiang 100", // Yes, I live at 100 Zhangjiang Street
            "Si, claro", // Yes, of course (sí without the accent)
            "Vale", // Good
            "Claro", // Of course
            "De acuerdo", // Agreed
            "Perfecto", // Perfect
            "Me parece bien", // Sounds good to me
            "Correcto", // Correct
            "Claro que sí, guárdalo", // Of course, save it
        )
        notYes(askEs, "Si puedes, recuérdalo", "Vivo en la calle Zhangjiang 100", "Recuerda mi dirección") // If you can, remember it for me (si without the accent means "if") / I live at... / remember my address
        no("Mejor no", // Better not
            "Todavía no", // Not yet
            "Olvídalo", // Forget it
            "Ahora no", // Not now
            "Espera", // Wait
        )
        mixed(askEs, "Sí, pero no la guardes") // Yes, but don't save it yet
        clean("Sí, exactamente") // Yes, exactly
        proposals("Puedo recordar tu dirección.", "¿Quieres que recuerde tu dirección?", "Te sugiero guardarla.", "¿Qué te parece si la guardo?", "Sería buena idea guardarla.")
        notProposals("He guardado tu dirección.", "Tu dirección está guardada.") // I have saved your address / your address is saved
    }

    @Test fun portuguese() {
        val askPt = "Posso guardar a tua morada." // I can save your address (a suggestion without a question mark)
        yes(askPt,
            "Sim, moro na rua Zhangjiang 100", // Yes, I live at 100 Zhangjiang Street
            "Claro", // Of course
            "Com certeza", // Sure
            "De acordo", // Agreed
            "Tá bom", // Okay
            "Está bem", // Good
            "Pode guardar", // You can save it
            "Sem problema", // No problem
        )
        notYes(askPt, "Moro na rua Zhangjiang 100", "Guarda a minha morada", "Pode ser") // I live at 100 Zhangjiang Road / save my address / that could work (could also mean "let's talk later")
        no("Não", "Melhor não", "Esquece", "Ainda não", "Por enquanto não") // No / better not / forget it / not yet / not for now
        mixed(askPt, "Sim, mas mais tarde") // Yes, but later
        clean("Sim, moro na rua Zhangjiang 100")
        proposals("Posso guardar a tua morada.", "Queres que eu guarde a morada?", "Quer que eu lembre a morada?", "Que tal eu guardar isso?")
        notProposals("Guardei a tua morada.", "A morada está guardada.") // I saved your address / the address is saved
    }

    @Test fun turkish() {
        val askTr = "Kaydedeyim mi" // Shall I save it? (a question without a question mark)
        yes(askTr,
            "Evet, adresim Zhangjiang Caddesi 100", // Yes, my address is 100 Zhangjiang Road
            "Tabii", "Tabi ki", // Of course
            "Tamam", // Good
            "Olur", // Fine
            "Elbette", // Of course
            "Peki", // All right
            "Doğru", // Correct
        )
        notYes(askTr, "Olur mu?", "Adresim Zhangjiang Caddesi 100") // Is that okay? / my address is 100 Zhangjiang Road
        no("Hayır", // No
            "Yapma", // Don't do it
            "Gerek yok", // Not needed
            "Unut", // Forget it
            "Olmaz", // No way
            "Dur", // Wait
            "Şimdilik değil", // Not for now
        )
        mixed(askTr, "Evet ama sonra") // Yes, but later
        clean("Evet, adresim Zhangjiang Caddesi 100")
        proposals("Kaydedeyim mi?", "Adresinizi hatırlayayım mı?", "Hatırlayabilirim.", "İster misiniz?", "Bunu kaydedeyim mi")
        notProposals("Adresinizi kaydettim.", "Tamam, kaydoldu.") // I saved your address / okay, it's saved
    }

    @Test fun arabic() {
        val askAr = "هل أحفظ هذا العنوان" // Shall I save this address? (a question without a question mark; «هل» is an interrogative word)
        yes(askAr,
            "نعم، عنواني هو تشانغجيانغ 100", // Yes, my address is 100 Zhangjiang Road
            "بلى", // Yes indeed
            "أجل", // Yes
            "حسناً، احفظه", // Okay, save it (with diacritics)
            "طيب", // Good
            "تمام", // Good
            "موافق", // Agreed
            "أكيد", // Of course
            "حاضر", // Okay
            "لا مشكلة، احفظه", // No problem, save it
            "نَعَمْ، عَنْوانِي هُوَ تْشَانْغْجِيَانْغ", // Yes, my address is Zhangjiang Road (the whole sentence with diacritics)
        )
        notYes(askAr, "عنواني هو تشانغجيانغ 100") // My address is 100 Zhangjiang Road
        no("لا", // No
            "لا داعي", // No need
            "لن أفعل", // I won't do it
            "إلغاء", // Cancel
            "انسَ ذلك", // Forget it
            "ليس الآن", // Not now
            "بدون", // Don't
        )
        mixed(askAr, "نعم، لكن لا تحفظ العنوان") // Yes, but don't save this address
        mixed("هل أحفظ هذا العنوان؟", "حسناً، لا تحفظ") // Okay, but don't save it (the Arabic question mark «؟» also counts as a question)
        clean("نعم، عنواني هو تشانغجيانغ 100", "لا مشكلة، احفظه", "نعم، هذا صحيح") // Yes, that's right
        proposals("هل أحفظ هذا العنوان؟", "هل أحفظ هذا العنوان", "أقترح أن أحفظ العنوان.", "يمكنني حفظ العنوان.")
        notProposals("حفظت العنوان.", "تم حفظ العنوان.") // I saved the address / the address is saved
    }

    @Test fun persian() {
        val askFa = "بهتره آدرس را یادت باشه." // You'd better remember this address (a suggestion without a question mark)
        yes(askFa,
            "بله، آدرسم چانگجیانگ ۱۰۰ است", // Yes, my address is 100 Zhangjiang Road
            "آره", // Yes
            "باشه", // Good
            "حتماً", // Definitely
            "خوبه", // Good
            "درسته", // Correct
            "قبول", // Agreed
            "مشکلی نیست", // No problem
        )
        notYes(askFa, "آدرسم چانگجیانگ ۱۰۰ است") // My address is 100 Zhangjiang Road
        no("نه", // No
            "نکن", // Don't do it
            "یادت نباشه", // Don't remember it
            "لغو", // Cancel
            "فراموش کن", // Forget it
            "لازم نیست", // Not needed
            "الان نه", // Not now
        )
        mixed(askFa, "بله، اما یادت نباشه") // Yes, but don't remember it
        mixed(askFa, "باشه ولی یادت نباشه") // Okay, but don't remember it
        clean("بله، آدرسم چانگجیانگ ۱۰۰ است", "بله، خانه‌ات چانگجیانگ ۱۰۰ است") // Yes, your home is at 100 Zhangjiang Road (with a zero-width joiner)
        proposals("می‌توانم آدرس را به خاطر بسپارم.", "آیا می‌خواهی آدرس را یادت باشد؟", "بهتره آدرس را یادت باشه.", "این آدرس رو به خاطر بسپارم")
        notProposals("آدرس را به خاطر سپردم.", "به خاطر داشتن آدرس مهم است.") // I remembered this address / remembering the address is important
    }

    @Test fun vietnamese() {
        val askVi = "Lưu lại nhé" // I'll save it, okay (a question without a question mark)
        yes(askVi,
            "Vâng, địa chỉ của mình là Zhangjiang 100", // Yes, my address is 100 Zhangjiang Road
            "Dạ", // Yes
            "Được", // Fine
            "Đúng rồi", // Correct
            "Đồng ý", // Agreed
            "Ổn", // No problem
            "Hay đấy", // Nice
            "Ổn, nhớ giúp nhé", // No problem, remember it for me
        )
        notYes(askVi, "Địa chỉ của mình là Zhangjiang 100", "Được không?", "Cứ nhớ đi", "Vang, ban nho giup dia chi nha") // My address is... / is that okay? / just remember it / "yes, remember the address for me" typed without tone marks
        no("Không", "Chưa", "Đừng", "Thôi", "Quên đi", "Chưa cần", "Bỏ đi") // No / not yet / don't / never mind / forget it / not needed yet / drop it
        mixed(askVi, "Vâng, nhưng để sau") // Yes, but later
        clean("Không vấn đề gì", "Đúng rồi, hãy nhớ giúp") // No problem / right, remember it for me
        proposals("Mình có thể nhớ địa chỉ này.", "Mình nên nhớ địa chỉ này không?", "Lưu lại nhé", "Được không")
        notProposals("Mình đã lưu địa chỉ.", "Địa chỉ đã được lưu.") // I've saved the address / the address is saved
    }

    @Test fun indonesian() {
        val askId = "Mau saya catat?" // Shall I note it down?
        yes(askId,
            "Iya, alamat saya Zhangjiang 100", // Yes, my address is 100 Zhangjiang Road
            "Ya, catat", // Yes, note it down
            "Boleh", "Boleh, catat", // Sure / sure, note it down
            "Silakan catat", // Please note it down
            "Tentu", // Of course
            "Setuju", // Agreed
            "Benar", // Correct
            "Sip", // Got it
            "Mantap", // Perfect
        )
        notYes(askId,
            "Boleh tolong catat alamat saya?", // Could you note down my address? (more words follow "boleh": it is a request, not a yes)
            "Yang tadi jangan dicatat", // Don't note down the one just now
            "Alamat saya Zhangjiang 100", // My address is 100 Zhangjiang Road
            "Mas, tolong catat alamatnya", // Bro, note down the address for me ("Mas" is a form of address)
        )
        no("Tidak", "Jangan", "Belum", "Batal", "Salah", "Nanti saja", "Lupakan saja") // No / don't / not yet / cancel / wrong / later / forget it
        mixed(askId, "Iya, tapi jangan alamat kantor") // Yes, but don't note down the office address
        clean("Iya, alamat saya Zhangjiang 100")
        proposals("Apakah kamu ingin saya mencatatnya?", "Maukah saya catat?", "Saya bisa mencatat alamatmu.", "Sebaiknya alamat ini dicatat.", "Boleh saya catat?")
        notProposals("Saya sudah mencatat alamatmu.", "Alamat sudah tersimpan.") // I've noted down your address / the address is saved
    }

    /**
     * One set per language (language block): when the user says yes in that language and the assistant proposed in that language last turn without a question mark, it must be registered too.
     * Recognizing a proposal cannot rely on the question mark alone; when a new language block is added, its phrasings must be added here as well, or the first assertion fails.
     */
    private val unpunctuatedNativeTurns: Map<String, Pair<List<String>, List<String>>> = mapOf(
        "zh-en" to (listOf("好的，我家住张江路100号", "Sure, it's Zhangjiang 100") to
            listOf("我建议把这个地址记下来", "I can remember it for you")),
        "zh-Hant" to (listOf("好的，我住在張江路100號", "沒錯") to
            listOf("我建議把這個地址記下來", "我可以幫你記住")),
        "ja" to (listOf("はい、住所は張江路100号です", "ええ") to
            listOf("住所を覚えておきましょう。", "覚えておくことはできます。")),
        "ko" to (listOf("네, 주소는 장강로 100호예요", "좋아요") to
            listOf("제가 기억해 둘게요.", "원하시면 기억해 드릴게요.")),
        "ru" to (listOf("Да, адрес — Чжанцзянлу 100", "Конечно") to
            listOf("Могу запомнить ваш адрес.", "Предлагаю сохранить адрес.")),
        "es" to (listOf("Sí, vivo en la calle Zhangjiang 100", "Claro") to
            listOf("Puedo recordar tu dirección.", "Te sugiero guardarla.")),
        "pt" to (listOf("Sim, moro na rua Zhangjiang 100", "Claro") to
            listOf("Posso guardar a tua morada.", "Sugiro guardar a morada.")),
        "tr" to (listOf("Evet, adresim Zhangjiang Caddesi 100", "Tamam") to
            listOf("Adresini kaydedeyim mi", "Hatırlayabilirim.")),
        "ar" to (listOf("نعم، عنواني هو تشانغجيانغ 100", "موافق") to // Yes, my address is 100 Zhangjiang Road / agreed
            listOf("هل أحفظ هذا العنوان", "يمكنني حفظ العنوان.", "أقترح أن أحفظ العنوان.")), // Shall I save this address / I can save the address / I suggest saving the address
        "fa" to (listOf("بله، آدرسم چانگجیانگ ۱۰۰ است", "باشه") to // Yes, my address is 100 Zhangjiang Road / okay
            listOf("می‌توانم آدرس را ذخیره کنم.", "می‌توانم آدرس را به خاطر بسپارم.", "بهتره آدرس را یادت باشه.")), // I can save the address / I can remember the address / you'd better remember the address
        "vi" to (listOf("Vâng, địa chỉ của mình là Zhangjiang 100", "Đồng ý") to
            listOf("Mình lưu địa chỉ này nhé", "Mình có thể nhớ địa chỉ này.")),
        "id" to (listOf("Iya, alamat saya Zhangjiang 100", "Setuju") to
            listOf("Saya bisa mencatat alamat ini.", "Sebaiknya alamat ini dicatat.")),
    )

    @Test fun everyLanguageRegistersAnUnpunctuatedNativeProposal() {
        assertEquals(MemoryConfirmations.languages.toSet(), unpunctuatedNativeTurns.keys)
        for ((lang, turns) in unpunctuatedNativeTurns) {
            val (replies, proposals) = turns
            for (proposal in proposals) {
                assertFalse("$lang 的提议不该带问号: $proposal", proposal.any { it in "?？؟" })
                for (reply in replies) assertTrue("$lang: 「$reply」 ← 「$proposal」", registered(reply, proposal))
            }
        }
    }

    // 单字的肯定(行、예)登记得上,只是不足 2 个字不能当引文——那是引文原有的规矩,不是没认出来
    @Test fun oneLetterConfirmationsAreRecognisedButTooShortToQuote() {
        for (text in listOf("行", "예", "응")) assertTrue(text, MemoryConfirmations.confirms(text))
        assertFalse(UserUtterances().apply { addPreviousConfirmation("行", ask, "succeeded") }.containsMemoryQuote("行"))
    }

    // A negation in any language vetoes, regardless of which language the sentence is in
    @Test fun aNegationInAnyLanguageVetoes() {
        for (text in listOf("Yes, pero no lo guardes", "Sure, ama sonra", "Okay, nhưng để sau", "好的, tapi jangan", "はい、but not now", "네, no")) {
            assertTrue(text, MemoryConfirmations.negates(text))
            assertFalse(text, registered(text, ask))
        }
    }
}
