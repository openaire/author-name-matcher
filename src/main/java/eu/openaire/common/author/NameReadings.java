package eu.openaire.common.author;

import com.ibm.icu.text.Transliterator;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/**
 * The Latin readings of a name written in another script: the words a Latin spelling of the same name may use.
 *
 * <p>
 * {@link AuthorNames#normalize} transliterates with ICU, which gives one reading per character and knows nothing of
 * names. That reads Japanese kanji as Mandarin (山田太郎 becomes "shan tian tai lang", not Taro Yamada), gives a Chinese
 * surname its everyday reading rather than its surname one (曾 "ceng", not Zeng) and only in mainland pinyin (陳 is
 * also Chan, Tan, Ch'en), writes Hangul as one word in a romanization few names follow (김철수 "gimcheolsu", not
 * Chul-soo Kim), and cannot write the vowels Arabic leaves unwritten (محمد "mhmd"). Measured on the authors of the
 * OpenAIRE graph whose ORCID is on a name in another script and on a Latin one, ICU finds the surname of the Latin
 * name for 90% of the Han names, 26% of the Hangul ones and 4% of those in Arabic script; the readings find 98%, 97%
 * and 83%.
 *
 * <p>
 * The readings add, to the words of the ICU transliteration, what dictionaries say a name is written as:
 * <ul>
 * <li>Chinese: the surname readings of CC-CEDICT (曾 zeng), their Wade-Giles (徐 hsu) and their Cantonese, Hokkien and
 * Teochew spellings (陳 chan, tan; 黃 wong, ng), the given name in pinyin, Wade-Giles and Cantonese (from Unihan), and
 * joined (zhiyuan, chihyuan);</li>
 * <li>Japanese: every reading JMnedict gives a surname or a given name (山田 yamada, 太郎 taro), with the long vowels
 * written and not (inoue, sato), and a foreign name in katakana by its consonants (トマゼッロ, Tomasello);</li>
 * <li>Korean: the syllables one by one, the surname as names spell it (김 kim, 이 lee), the given name in the
 * romanizations in use (철수 cheolsu, chulsoo), whichever order the parts come in;</li>
 * <li>Arabic script: the consonant skeleton of each word and of two words joined, with the letters Persian pronounces
 * alike taken together (مرتضی, Morteza; حسن زاده, Hasanzadeh).</li>
 * </ul>
 * A skeleton is a reading of its own, marked by a first character no word has ({@code ~} for Arabic script,
 * {@code ^} for katakana): {@link #matches} compares a Latin word with it by the same key.
 *
 * <p>
 * More readings find more of the right names and some of the wrong ones: two people writing their surname alike (王
 * and 黃 are both Wong) share a reading. The readings are for telling whether two spellings can be one name - a
 * Latin one and one in another script - not for telling two people apart.
 *
 * <p>
 * The dictionaries are loaded once, on the first name that needs them, and take about 90 MB. A name written in ASCII
 * needs none of them.
 */
public final class NameReadings {

	private static final ThreadLocal<Transliterator> ANY = ThreadLocal
		.withInitial(() -> Transliterator.getInstance("Any-Latin; Latin-ASCII"));
	private static final ThreadLocal<Transliterator> KANA = ThreadLocal
		.withInitial(() -> Transliterator.getInstance("Katakana-Hiragana; Hiragana-Latin; Latin-ASCII"));
	private static final ThreadLocal<Transliterator> HANGUL = ThreadLocal
		.withInitial(() -> Transliterator.getInstance("Hangul-Latin; Latin-ASCII"));

	private static final Pattern NON_LETTERS = Pattern.compile("[^a-z]+");
	private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
	private static final Pattern KANA_LETTER = Pattern.compile("[\\p{IsHiragana}\\p{IsKatakana}]");
	private static final Pattern HANGUL_LETTER = Pattern.compile("\\p{IsHangul}");
	private static final Pattern ARABIC_LETTER = Pattern.compile("\\p{IsArabic}");
	private static final Pattern KATAKANA_WORD = Pattern.compile("[\\p{IsKatakana}ー]+");
	private static final Pattern KANA_WORD = Pattern.compile("[\\p{IsHiragana}\\p{IsKatakana}ー]+");

	/** The most joined spellings of one given name kept, beyond which the variants of its syllables are kept alone. */
	private static final int MAX_JOINED = 600;

	/** The prefix of a consonant skeleton of a word in Arabic script, see {@link #abjad}. */
	public static final String ABJAD = "~";

	/** The prefix of the consonant key of a word in katakana, see {@link #kanaKey}. */
	public static final String KATAKANA = "^";

	private NameReadings() {
	}

	// ---------------------------------------------------------------- the dictionaries

	private static final class Dictionaries {
		static final Map<String, List<String>> ZH_SURNAMES = load("zh-surnames");
		static final Map<String, List<String>> ZH_WADE_GILES = load("zh-wade-giles");
		static final Map<String, List<String>> ZH_CANTONESE = load("zh-cantonese");
		static final Map<String, List<String>> JA_SURNAMES = load("ja-surnames");
		static final Map<String, List<String>> JA_GIVEN = load("ja-given");
		static final Map<String, List<String>> KO_SURNAMES = load("ko-surnames");

		private static Map<String, List<String>> load(String name) {
			final String path = "readings/" + name + ".tsv.gz";
			final Map<String, List<String>> m = new HashMap<>();
			try (InputStream in = NameReadings.class.getResourceAsStream(path)) {
				if (in == null) {
					throw new IllegalStateException("missing resource " + path);
				}
				final BufferedReader r = new BufferedReader(
					new InputStreamReader(new GZIPInputStream(in), StandardCharsets.UTF_8));
				for (String l; (l = r.readLine()) != null;) {
					final int tab = l.indexOf('\t');
					if (tab > 0) {
						m.put(l.substring(0, tab), Arrays.asList(l.substring(tab + 1).split(",")));
					}
				}
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			return m;
		}
	}

	private static List<String> get(Map<String, List<String>> dictionary, String key) {
		final List<String> v = dictionary.get(key);
		return v == null ? Collections.<String> emptyList() : v;
	}

	// ---------------------------------------------------------------- the readings

	/**
	 * The words a Latin spelling of the name may use: those of its ICU transliteration, and, for a name written in
	 * another script, those the dictionaries give it. Lower case ASCII, of two letters or more but for the skeletons.
	 *
	 * @return empty when the name is null
	 */
	public static Set<String> readings(String name) {
		final Set<String> words = new LinkedHashSet<>();
		if (name == null) {
			return words;
		}
		words.addAll(icuWords(name));
		if (isAscii(name)) {
			return words;
		}
		final Set<String> more = new LinkedHashSet<>();
		if (HANGUL_LETTER.matcher(name).find()) {
			more.addAll(korean(name));
		} else if (KANA_LETTER.matcher(name).find()) {
			more.addAll(japanese(name));
		} else if (HAN.matcher(name).find()) {
			// a name in Han characters alone may be Chinese or Japanese: both readings
			more.addAll(chinese(name));
			more.addAll(japanese(name));
		} else if (ARABIC_LETTER.matcher(name).find()) {
			more.addAll(arabic(name));
		}
		for (String w : more) {
			if (w.length() > 1 || w.startsWith(ABJAD) || w.startsWith(KATAKANA)) {
				words.add(w);
			}
		}
		return words;
	}

	/**
	 * Whether a word of a Latin spelling is one of the readings: as a word, or by the consonant skeleton of a word in
	 * Arabic script or the consonant key of one in katakana.
	 *
	 * @param readings as {@link #readings} gives them
	 * @param latinWord a word of a Latin name, lower case
	 */
	public static boolean matches(Set<String> readings, String latinWord) {
		if (readings.contains(latinWord)) {
			return true;
		}
		boolean abjad = false;
		for (String r : readings) {
			if (r.startsWith(ABJAD)) {
				abjad = true;
				break;
			}
		}
		final String skeleton = abjad ? skeleton(latinWord) : null;
		final String kanaKey = kanaKey(latinWord);
		for (String r : readings) {
			if (r.startsWith(ABJAD)) {
				if (skeleton.length() >= 2 && skeleton.equals(r.substring(1))) {
					return true;
				}
			} else if (r.startsWith(KATAKANA)) {
				if (kanaKey.length() >= 2 && kanaKey.equals(r.substring(1))) {
					return true;
				}
			} else if (abjad) {
				// a name in Arabic script: the words of its transliteration, compared by skeleton too
				if (!skeleton.isEmpty() && skeleton.equals(skeleton(r))) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isAscii(String s) {
		for (int i = 0; i < s.length(); i++) {
			if (s.charAt(i) > 0x7F) {
				return false;
			}
		}
		return true;
	}

	private static List<String> latinWords(String s) {
		final List<String> out = new ArrayList<>();
		for (String w : NON_LETTERS.split(ANY.get().transliterate(s).toLowerCase())) {
			if (!w.isEmpty()) {
				out.add(w);
			}
		}
		return out;
	}

	private static Set<String> icuWords(String name) {
		final Set<String> out = new LinkedHashSet<>();
		for (String w : latinWords(name)) {
			if (w.length() > 1) {
				out.add(w);
			}
		}
		return out;
	}

	private static List<String> cartesian(List<List<String>> parts) {
		List<String> acc = Collections.singletonList("");
		for (List<String> p : parts) {
			if (p.isEmpty()) {
				return Collections.emptyList();
			}
			final List<String> next = new ArrayList<>();
			for (String a : acc) {
				for (String b : p) {
					next.add(a + b);
				}
			}
			acc = next;
		}
		return acc;
	}

	// ---------------------------------------------------------------- Chinese

	static Set<String> chinese(String name) {
		final Set<String> out = new LinkedHashSet<>();
		for (String part : name.replaceAll("[^\\p{IsHan}]+", " ").trim().split(" ")) {
			if (part.isEmpty()) {
				continue;
			}
			// a part of its own may be the surname alone, written after the given name or apart from it
			if (part.length() <= 2) {
				out.addAll(get(Dictionaries.ZH_SURNAMES, part));
			}
			if (part.length() <= 3) {
				out.addAll(cantonese(part));
				// a given name written apart: Zhiyuan, Chih-yuan
				if (part.length() >= 2) {
					out.addAll(givenName(part));
				}
			}
			// the surname is the first one or two characters of the part, a two-character one first
			for (int n = Math.min(2, part.length() - 1); n >= 1; n--) {
				final List<String> surname = get(Dictionaries.ZH_SURNAMES, part.substring(0, n));
				if (surname.isEmpty()) {
					continue;
				}
				out.addAll(surname);
				out.addAll(givenName(part.substring(n)));
				out.addAll(cantonese(part.substring(n)));
				break;
			}
		}
		return out;
	}

	/** A Chinese given name in pinyin and in Wade-Giles, syllable by syllable and joined. */
	private static Set<String> givenName(String han) {
		final Set<String> out = new LinkedHashSet<>();
		final List<String> syllables = latinWords(han);
		out.addAll(syllables);
		out.add(String.join("", syllables));
		final List<List<String>> wadeGiles = new ArrayList<>();
		for (String s : syllables) {
			final List<String> w = get(Dictionaries.ZH_WADE_GILES, s);
			wadeGiles.add(w);
			out.addAll(w);
		}
		out.addAll(cartesian(wadeGiles));
		return out;
	}

	/** The Hong Kong spellings of the Cantonese reading of the characters, from Unihan's jyutping. */
	private static Set<String> cantonese(String han) {
		final List<List<String>> parts = new ArrayList<>();
		for (int i = 0; i < han.length(); i++) {
			final List<String> jyutping = get(Dictionaries.ZH_CANTONESE, String.valueOf(han.charAt(i)));
			if (jyutping.isEmpty()) {
				return Collections.emptySet();
			}
			parts.add(hongKong(jyutping.get(0)));
		}
		final Set<String> out = new LinkedHashSet<>();
		for (List<String> p : parts) {
			out.addAll(p);
		}
		final List<String> joined = cartesian(parts);
		if (joined.size() <= 200) {
			out.addAll(joined);
		}
		return out;
	}

	private static final String[] JYUTPING_INITIALS = { "gw", "kw", "ng", "b", "p", "m", "f", "d", "t", "n", "l", "g",
		"k", "h", "w", "z", "c", "s", "j" };
	private static final Map<String, String[]> HK_INITIALS = new HashMap<>();
	private static final Map<String, String[]> HK_FINALS = new HashMap<>();

	static {
		HK_INITIALS.put("z", new String[] { "ch", "ts", "tz", "j" });
		HK_INITIALS.put("c", new String[] { "ch", "ts", "tsz" });
		HK_INITIALS.put("j", new String[] { "y", "" });
		HK_INITIALS.put("gw", new String[] { "kw", "gw" });
		HK_INITIALS.put("g", new String[] { "k", "g" });
		HK_INITIALS.put("d", new String[] { "t", "d" });
		HK_INITIALS.put("b", new String[] { "p", "b" });
		HK_INITIALS.put("s", new String[] { "s", "sh" });
		HK_FINALS.put("aa", new String[] { "a", "ah" });
		HK_FINALS.put("i", new String[] { "i", "ee", "ze", "yi", "e" });
		HK_FINALS.put("yu", new String[] { "u", "yu", "ue" });
		HK_FINALS.put("eoi", new String[] { "ui", "eui", "ue" });
		HK_FINALS.put("eon", new String[] { "un", "eun" });
		HK_FINALS.put("eot", new String[] { "ut" });
		HK_FINALS.put("oeng", new String[] { "eung", "eong", "oeng" });
		HK_FINALS.put("oek", new String[] { "euk", "eok" });
		HK_FINALS.put("ou", new String[] { "o", "ou", "oh" });
		HK_FINALS.put("ei", new String[] { "ei", "ee", "i" });
		HK_FINALS.put("u", new String[] { "u", "oo" });
		HK_FINALS.put("ung", new String[] { "ung", "oong", "ong" });
		HK_FINALS.put("uk", new String[] { "uk", "ook" });
		HK_FINALS.put("o", new String[] { "o", "oh" });
		HK_FINALS.put("aau", new String[] { "au", "ow" });
		HK_FINALS.put("aai", new String[] { "ai", "aai" });
		HK_FINALS.put("ing", new String[] { "ing", "eng" });
		HK_FINALS.put("ik", new String[] { "ik", "ek" });
		HK_FINALS.put("im", new String[] { "im", "iem" });
		HK_FINALS.put("in", new String[] { "in", "een" });
		HK_FINALS.put("e", new String[] { "e", "eh" });
	}

	/** A jyutping syllable as Hong Kong names spell it: Chan, Cheung, Wong, Tsui. */
	static List<String> hongKong(String jyutping) {
		final String s = jyutping.replaceAll("\\d", "");
		String initial = "";
		String fin = s;
		for (String i : JYUTPING_INITIALS) {
			if (s.startsWith(i) && s.length() > i.length()) {
				initial = i;
				fin = s.substring(i.length());
				break;
			}
		}
		final String[] initials = HK_INITIALS.containsKey(initial) ? HK_INITIALS.get(initial)
			: new String[] { initial };
		final String[] finals = HK_FINALS.containsKey(fin) ? HK_FINALS.get(fin)
			: new String[] { fin.replace("aa", "a") };
		final Set<String> out = new LinkedHashSet<>();
		for (String a : initials) {
			for (String b : finals) {
				if (!(a + b).isEmpty()) {
					out.add((a + b).replace("yy", "y"));
				}
			}
		}
		return new ArrayList<>(out);
	}

	// ---------------------------------------------------------------- Japanese

	static Set<String> japanese(String name) {
		final Set<String> out = new LinkedHashSet<>();
		final String[] parts = name
			.replaceAll("[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー々]+", " ")
			.trim()
			.split(" ");
		if (parts.length >= 2) {
			for (String part : parts) {
				out.addAll(japanesePart(part, Dictionaries.JA_SURNAMES));
				out.addAll(japanesePart(part, Dictionaries.JA_GIVEN));
			}
		} else if (parts.length == 1 && !parts[0].isEmpty()) {
			final String n = parts[0];
			if (KANA_WORD.matcher(n).matches()) {
				out.addAll(japanesePart(n, Dictionaries.JA_SURNAMES));
				return out;
			}
			// a surname and a given name written together: every place they may part
			for (int i = 1; i < n.length(); i++) {
				final List<String> surname = get(Dictionaries.JA_SURNAMES, n.substring(0, i));
				final List<String> given = get(Dictionaries.JA_GIVEN, n.substring(i));
				if (!surname.isEmpty() && !given.isEmpty() && surname.size() * given.size() <= 400) {
					out.addAll(surname);
					out.addAll(given);
				}
			}
			out.addAll(get(Dictionaries.JA_SURNAMES, n));
		}
		return out;
	}

	private static Set<String> japanesePart(String part, Map<String, List<String>> dictionary) {
		final Set<String> out = new LinkedHashSet<>();
		if (KATAKANA_WORD.matcher(part).matches()) {
			// katakana writes a foreign name as it sounds: its consonants are what a Latin spelling shares
			out.addAll(romajis(part));
			out.add(KATAKANA + kanaKey(KANA.get().transliterate(part)));
		} else if (KANA_WORD.matcher(part).matches()) {
			out.addAll(romajis(part));
		} else {
			out.addAll(get(dictionary, part));
		}
		return out;
	}

	/** The romaji of the kana, with and without the long vowels: Inoue and Ishii write theirs, Sato and Ono do not. */
	private static List<String> romajis(String kana) {
		final String full = KANA.get().transliterate(kana).toLowerCase().replace("'", "");
		final String folded = full
			.replace("ou", "o")
			.replace("oo", "o")
			.replace("uu", "u")
			.replace("aa", "a")
			.replace("ii", "i");
		return full.equals(folded) ? Collections.singletonList(full) : Arrays.asList(folded, full);
	}

	/**
	 * The consonants of a name as katakana keeps them: r and l one sound, b and v, s, z and ts, the vowels katakana
	 * adds after each consonant left out with the others.
	 */
	static String kanaKey(String latin) {
		String s = latin.toLowerCase().replaceAll("[^a-z]", "");
		s = s
			.replace("ph", "f")
			.replace("th", "s")
			.replace("ck", "k")
			.replace("tsu", "s")
			.replace("ts", "s")
			.replace("sh", "s")
			.replace("ch", "c")
			.replace("j", "z")
			.replace("x", "ks")
			.replace("q", "k");
		s = s.replace('l', 'r').replace('v', 'b').replace('z', 's').replace('c', 'k').replace('w', 'u');
		return s.replaceAll("[aeiouy]", "").replaceAll("(.)\\1+", "$1");
	}

	// ---------------------------------------------------------------- Korean

	static Set<String> korean(String name) {
		final Set<String> out = new LinkedHashSet<>();
		for (String part : name.replaceAll("[^\\p{IsHangul}]+", " ").trim().split(" ")) {
			if (part.isEmpty()) {
				continue;
			}
			final List<String> syllables = new ArrayList<>();
			for (int i = 0; i < part.length(); i++) {
				syllables.add(HANGUL.get().transliterate(String.valueOf(part.charAt(i))));
			}
			out.addAll(syllables);
			out.add(String.join("", syllables));
			// the part is the surname alone, written after the given name or apart from it
			if (part.length() <= 2) {
				out.addAll(get(Dictionaries.KO_SURNAMES, part));
			}
			// the part starts with a surname of two syllables, or of one: what follows is the given name
			int given = 0;
			if (part.length() >= 3 && Dictionaries.KO_SURNAMES.containsKey(part.substring(0, 2))) {
				given = 2;
			} else if (part.length() >= 2 && Dictionaries.KO_SURNAMES.containsKey(part.substring(0, 1))) {
				given = 1;
			}
			if (given > 0) {
				out.addAll(get(Dictionaries.KO_SURNAMES, part.substring(0, given)));
			}
			// the given name: the part after a surname, or a part of two or three syllables that has none
			if (given > 0 || part.length() <= 3) {
				final List<List<String>> variants = new ArrayList<>();
				for (String s : syllables.subList(given, syllables.size())) {
					final List<String> v = koreanSyllable(s);
					variants.add(v);
					out.addAll(v);
				}
				final List<String> joined = cartesian(variants);
				if (joined.size() <= MAX_JOINED) {
					out.addAll(joined);
				}
			}
		}
		return out;
	}

	private static final String[][] KOREAN_VOWELS = { { "yeo", "you", "yo", "yeo" }, { "eo", "u", "o", "ou", "eo" },
		{ "eu", "u", "eu" }, { "ae", "e", "ai", "ae" }, { "oe", "oi", "oe" }, { "ui", "ee", "i", "ui", "eui" },
		{ "wo", "weo", "wo" }, { "u", "oo", "u" }, { "i", "ee", "i" } };
	private static final String[][] KOREAN_INITIALS = { { "g", "k" }, { "d", "t" }, { "b", "p" }, { "j", "ch" },
		{ "s", "sh" }, { "n", "r" }, { "l", "r" }, { "r", "l" } };

	/** A syllable in Revised Romanization, as names write it in the other romanizations in use. */
	static List<String> koreanSyllable(String rr) {
		final Set<String> v = new LinkedHashSet<>();
		v.add(rr);
		for (String[] f : KOREAN_VOWELS) {
			for (String s : new ArrayList<>(v)) {
				if (s.contains(f[0])) {
					for (int i = 1; i < f.length; i++) {
						v.add(s.replace(f[0], f[i]));
					}
				}
			}
		}
		for (String s : new ArrayList<>(v)) {
			for (String[] f : KOREAN_INITIALS) {
				if (s.startsWith(f[0]) && !s.startsWith(f[1])) {
					v.add(f[1] + s.substring(f[0].length()));
				}
			}
		}
		// a syllable without an initial consonant: u, a and o as names write them
		for (String s : new ArrayList<>(v)) {
			if (s.startsWith("u") || s.startsWith("oo")) {
				v.add("w" + s);
			}
			if (s.equals("a") || s.equals("o")) {
				v.add(s + "h");
			}
		}
		// a final consonant written as it sounds
		for (String s : new ArrayList<>(v)) {
			if (s.endsWith("g") && !s.endsWith("ng")) {
				v.add(s.substring(0, s.length() - 1) + "k");
			}
			if (s.endsWith("b")) {
				v.add(s.substring(0, s.length() - 1) + "p");
			}
		}
		return v.stream().limit(32).collect(Collectors.toList());
	}

	// ---------------------------------------------------------------- Arabic script

	static Set<String> arabic(String name) {
		final Set<String> out = new LinkedHashSet<>();
		final List<String> words = new ArrayList<>();
		for (String w : name.replaceAll("[^\\p{IsArabic}\\s\\u200C]", " ").split("[\\s\\u200C]+")) {
			if (!w.isEmpty()) {
				words.add(w);
			}
		}
		for (int i = 0; i < words.size(); i++) {
			out.add(abjad(words.get(i)));
			// Persian writes apart a compound a Latin spelling joins: Hasan zadeh, Hasanzadeh
			if (i + 1 < words.size()) {
				out.add(abjad(words.get(i) + words.get(i + 1)));
			}
		}
		return out;
	}

	/** An Arabic-script word without its vowel marks and tatweel, its alef and yeh forms made one. */
	static String arabicKey(String w) {
		return w
			.replaceAll("[\\u064B-\\u065F\\u0670\\u0640]", "")
			.replace('أ', 'ا')
			.replace('إ', 'ا')
			.replace('آ', 'ا')
			.replace('ى', 'ي')
			.replace('ک', 'ك')
			.replace('ی', 'ي');
	}

	private static final Map<Character, Character> ABJAD_CLASSES = new LinkedHashMap<>();

	static {
		abjadClass('b', "ب");
		abjadClass('p', "پ");
		abjadClass('t', "تط");
		abjadClass('s', "ثسص");
		abjadClass('j', "ج");
		abjadClass('c', "چ");
		abjadClass('h', "ح");
		abjadClass('x', "خ");
		abjadClass('d', "د");
		abjadClass('z', "ذزضظژ");
		abjadClass('r', "ر");
		abjadClass('$', "ش");
		abjadClass('q', "غق");
		abjadClass('f', "ف");
		abjadClass('k', "كک");
		abjadClass('g', "گ");
		abjadClass('l', "ل");
		abjadClass('m', "م");
		abjadClass('n', "ن");
	}

	private static void abjadClass(char latin, String letters) {
		for (char c : letters.toCharArray()) {
			ABJAD_CLASSES.put(c, latin);
		}
	}

	/**
	 * The consonant skeleton of a word in Arabic script, in the classes {@link #skeleton} puts a Latin spelling in:
	 * the vowel letters, ain and hamza left out, the letters Persian pronounces alike taken together, a final heh or
	 * teh marbuta not written.
	 */
	static String abjad(String word) {
		final String k = arabicKey(word);
		final StringBuilder b = new StringBuilder();
		for (int i = 0; i < k.length(); i++) {
			final char c = k.charAt(i);
			final boolean last = i == k.length() - 1;
			if (c == 'ه' || c == 'ة') {
				if (!last) {
					b.append('h');
				}
			} else if (ABJAD_CLASSES.containsKey(c)) {
				b.append(ABJAD_CLASSES.get(c));
			}
		}
		String s = b.toString().replaceAll("(.)\\1+", "$1");
		if (k.startsWith("ال") && s.startsWith("l") && s.length() > 3) {
			s = s.substring(1);
		}
		return ABJAD + s;
	}

	/** The consonant skeleton of a Latin word, as {@link #abjad} gives that of a word in Arabic script. */
	static String skeleton(String latinWord) {
		String s = latinWord.toLowerCase();
		if (s.startsWith(ABJAD)) {
			return s.substring(1);
		}
		s = s
			.replace("kh", "x")
			.replace("sh", "$")
			.replace("ch", "c")
			.replace("zh", "z")
			.replace("th", "t")
			.replace("dh", "z")
			.replace("gh", "q")
			.replace("ph", "f")
			.replace("dj", "j")
			.replace("ou", "u");
		if (s.endsWith("h") && s.length() > 2) {
			s = s.substring(0, s.length() - 1);
		}
		return s.replaceAll("[aeiouywv']", "").replaceAll("(.)\\1+", "$1");
	}
}
