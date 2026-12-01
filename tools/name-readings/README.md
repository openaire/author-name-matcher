# Building the name-reading dictionaries

`NameReadings` loads the gzipped TSV files under
`src/main/resources/eu/openaire/common/author/readings/`. They are made from the dictionaries below by
`Build.java`, which loads them through `Readings.java`, the prototype of `NameReadings`.

## Sources

| file | made from | licence |
|---|---|---|
| `zh-surnames` | [CC-CEDICT](https://www.mdbg.net/chinese/dictionary?page=cedict) entries defined as a surname, their pinyin and Wade-Giles (pinyin4j), and `zh_surnames.tsv`: Cantonese, Hokkien, Teochew and older spellings of common surnames, written by hand | CC BY-SA 4.0 (CC-CEDICT) |
| `zh-wade-giles` | pinyin syllable to Wade-Giles, from [pinyin4j](https://github.com/belerweb/pinyin4j) 2.5.1 | BSD |
| `zh-cantonese` | the first `kCantonese` reading of each character, from the Unicode [Unihan](https://www.unicode.org/charts/unihan.html) database | Unicode License v3 |
| `ja-surnames`, `ja-given` | every reading [JMnedict](https://www.edrdg.org/enamdict/enamdict_doc.html) gives a name tagged surname, given, fem, masc or unclass, in Hepburn, long vowels written and not | CC BY-SA 4.0 (EDRDG) |
| `ko-surnames` | `ko_surnames.tsv`: the spellings of common Korean surnames, written by hand | |

## Running it

```sh
mkdir dict && cd dict
curl -O http://ftp.edrdg.org/pub/Nihongo/JMnedict.xml.gz && gunzip -k JMnedict.xml.gz
curl -O https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz && gunzip -k cedict_1_0_ts_utf-8_mdbg.txt.gz
curl -O https://www.unicode.org/Public/UCD/latest/ucd/Unihan.zip && unzip Unihan.zip Unihan_Readings.txt
cd ..
CP=icu4j-79.1.jar:pinyin4j-2.5.1.jar
javac -cp $CP -d out Readings.java Build.java
java -Xmx6g -cp $CP:out Build dict ../../src/main/resources/eu/openaire/common/author/readings
```

`Build` is run from this directory, where it finds the two hand-written tables. It also writes `ar-words`, the
Arabic-script words aligned with the Latin variants of the same person in JRC-Names, when `dict/jrc-entities.gz` is
there: that table is not shipped, because the JRC-Names licence grants a personal use, and the consonant skeletons
find nearly as much without it (82.5% of the surnames against 82.9%, with fewer false matches).
