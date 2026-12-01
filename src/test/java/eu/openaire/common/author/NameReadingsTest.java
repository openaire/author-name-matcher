package eu.openaire.common.author;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NameReadingsTest {

	/** Whether every word of the Latin spelling is one of the readings of the name. */
	private static void reads(String name, String latin) {
		final Set<String> readings = NameReadings.readings(name);
		for (String w : latin.toLowerCase().split("[^a-z]+")) {
			if (w.length() > 1) {
				assertTrue(NameReadings.matches(readings, w), () -> name + " should read '" + w + "' of " + latin
					+ ": " + readings);
			}
		}
	}

	@Test
	public void aNameInAsciiIsItsWords() {
		assertEquals(
			new java.util.LinkedHashSet<>(Arrays.asList("paolo", "manghi")), NameReadings.readings("Manghi, Paolo"));
		assertTrue(NameReadings.readings(null).isEmpty());
	}

	@Test
	public void aChineseSurnameReadsAsASurname() {
		// ICU reads 曾 ceng and 单 dan, their everyday readings
		reads("曾国藩", "Zeng Guofan");
		reads("单雄信", "Shan Xiongxin");
		reads("区家麟", "Ou Jialin");
	}

	@Test
	public void aChineseNameReadsInTheRomanizationsInUse() {
		reads("徐志摩", "Hsu Chih-mo");
		reads("陳水扁", "Chan");
		reads("陳水扁", "Tan");
		reads("黃仁勳", "Wong");
		reads("張學友", "Cheung Hok-yau");
	}

	@Test
	public void aChineseNameReadsInEitherOrder() {
		reads("曾 静涵", "Jinghan Zeng");
		reads("惠貞 蕭", "Hui-chen Hsiao");
		reads("缪永伟", "Yongwei Miao");
	}

	@Test
	public void aJapaneseNameReadsAsJapanese() {
		// ICU reads kanji as Mandarin: shan tian tai lang
		reads("山田太郎", "Taro Yamada");
		reads("根岸英一", "Eiichi Negishi");
		reads("井上 誠", "Makoto Inoue");
		reads("石井", "Ishii");
		reads("やまだ たろう", "Yamada Taro");
	}

	@Test
	public void aForeignNameInKatakanaReadsByItsConsonants() {
		reads("トマゼッロ, フェデリーコ", "Federico Tomasello");
		reads("フランツ, イヴォンヌ", "Yvonne Franz");
	}

	@Test
	public void aKoreanNameReadsInTheRomanizationsInUse() {
		// ICU writes gimcheolsu, one word
		reads("김철수", "Chul-soo Kim");
		reads("박지성", "Park Ji-sung");
		reads("희영 마", "Hee Young Ma");
		reads("미옥 김", "Mi-Ok Kim");
		reads("남궁민", "Namkoong Min");
	}

	@Test
	public void aNameInArabicScriptReadsByItsConsonants() {
		// ICU writes mhmd ly
		reads("محمد علي", "Mohammed Ali");
		reads("مرتضی", "Morteza");
		reads("حسن زاده, علیرضا", "Alireza Hasanzadeh");
		reads("فاطمه سادات علوی", "Fatemeh Alavi");
	}

	@Test
	public void theReadingsAreNotEveryName() {
		final Set<String> yamada = NameReadings.readings("山田太郎");
		assertFalse(NameReadings.matches(yamada, "suzuki"));
		final Set<String> kim = NameReadings.readings("김철수");
		assertFalse(NameReadings.matches(kim, "park"));
		final Set<String> mohammed = NameReadings.readings("محمد علي");
		assertFalse(NameReadings.matches(mohammed, "hassan"));
	}

	@Test
	public void aSkeletonIsNotAWord() {
		for (String r : NameReadings.readings("محمد علي")) {
			assertTrue(r.startsWith(NameReadings.ABJAD) || r.matches("[a-z]{2,}"), r);
		}
	}
}
