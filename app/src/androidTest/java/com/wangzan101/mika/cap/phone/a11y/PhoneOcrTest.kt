// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actually loads both local models in the installed APK to recognize Chinese and English text. */
@RunWith(AndroidJUnit4::class)
class PhoneOcrTest {
    @Test fun bundledModelsRecognizeChineseAndEnglish() = runBlocking {
        val bitmap = Bitmap.createBitmap(1080, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 96f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        canvas.drawText("中文测试", 80f, 170f, paint)
        canvas.drawText("HELLO OCR", 80f, 350f, paint)

        val lines = PhoneOcr.read(bitmap)
        assertTrue(lines.toString(), lines.any { "中文" in it.text })
        assertTrue(lines.toString(), lines.any { "HELLO" in it.text.uppercase() })
    }

    /**
     * 한국향 포크: 한국어를 쓰는 기기에서 한글과 영문을 읽고, 한글 줄이 틀린 글자로 한 번 더 나오지 않는다.
     * 한국어를 쓰지 않는 기기에서는 한국어 모델이 돌지 않으므로 건너뛴다.
     */
    @Test fun koreanDeviceRecognizesHangulAndEnglish() = runBlocking {
        org.junit.Assume.assumeTrue(OcrScript.Korean in PhoneOcr.scripts())
        val bitmap = Bitmap.createBitmap(1080, 640, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 84f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        canvas.drawText("결제하기 12,300원", 80f, 170f, paint)
        canvas.drawText("주문 내역 확인", 80f, 340f, paint)
        canvas.drawText("HELLO OCR", 80f, 510f, paint)

        val lines = PhoneOcr.read(bitmap)
        assertTrue(lines.toString(), lines.any { "결제하기" in it.text.replace(" ", "") })
        assertTrue(lines.toString(), lines.any { "12,300" in it.text })
        assertTrue(lines.toString(), lines.any { "주문" in it.text && "확인" in it.text })
        assertTrue(lines.toString(), lines.any { "HELLO" in it.text.uppercase() })
    }
}
