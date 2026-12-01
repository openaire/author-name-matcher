# author-name-matcher
A set of utilities for matching author names

## Names in other scripts

`NameReadings.readings(name)` gives the words a Latin spelling of a name written in another script may use, and
`NameReadings.matches(readings, word)` tells whether a word of a Latin name is one of them. Beyond the ICU
transliteration `AuthorNames.normalize` uses, it reads Chinese surnames as surnames and in the romanizations in use
(Wade-Giles, Cantonese, Hokkien), Japanese names with their Japanese readings, Korean names in the romanizations names
follow, and names in Arabic script by their consonants. The dictionaries it loads, and how they are built, are
described in [tools/name-readings](tools/name-readings/README.md); some of them are licensed CC BY-SA 4.0.
