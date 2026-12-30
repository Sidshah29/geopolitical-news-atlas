# Geopolitical News Atlas

Which countries is the rest of the world writing about, in what tone, and over which stories? The atlas reads the [GDELT](https://www.gdeltproject.org/) global news feed in 60-odd languages, removes reprints, groups articles into stories across languages, reads the tone of each headline, and puts the result on a map. An independent project, designed in 2025.

**[Open the atlas](https://sidshah29.github.io/geopolitical-news-atlas/)** · [Results](docs/RESULTS.md) · [Architecture](ARCHITECTURE.md)

![The atlas: a globe with countries coloured by tone and circles sized by foreign attention, beside a table of the most watched countries](docs/atlas.jpg)

## What it finds

The published atlas covers 1 to 14 May 2025, sampled every two hours: 606,260 articles, 14,324 outlets, 64 languages. Told nothing about the period, it reports these as the sharpest rises in foreign attention:

| Country | Day | Rise | What happened |
| --- | --- | --- | --- |
| Pakistan | 7 May | 3.4× | India struck targets in Pakistan |
| Peru | 8 May | 3.1× | Robert Prevost, for years a bishop in Peru, became Pope Leo XIV |
| Uruguay | 14 May | 2.9× | José Mujica, the former president, had died the day before |
| Saudi Arabia | 13 May | 2.9× | Donald Trump opened his Gulf tour in Riyadh |
| Qatar | 12 May | 2.1× | Trump defended accepting an aircraft from Qatar |
| India | 7 May | 2.1× | India struck targets in Pakistan |
| Romania | 4 May | 2.1× | First round of the rerun presidential election |
| Turkey | 12 May | 1.9× | Vladimir Putin proposed direct talks with Ukraine in Istanbul |

## What makes it more than a map of article counts

- **A wire story printed by forty papers is one report.** Reprints are found without the text, which GDELT never publishes, from the spacing of the themes inside it. On near-certain reprints it finds 80% in English and 82% in translation.
- **Only foreign coverage counts as attention.** Otherwise the map shows who has the largest press.
- **Stories cross languages.** Mentions, not words, link a Turkish report to a Spanish one.
- **Tone is corrected for who is writing.** A regression separates how a country is covered from how gloomy its coverers are. Two random halves of the world's outlets then agree better about a country (correlation 0.90 against 0.85 for plain averages).
- **Sweden is not that interesting.** GDELT's translation turns the Spanish *ante* ("before") into "suede", and its geocoder reads that as the French for Sweden. 14% of Spanish articles were tagged with Sweden until the atlas learned to ignore it, along with five similar cases.
- **Choices are measured.** Those about places and stories were made on the first week and are reported on the second. What did not work is in the [results](docs/RESULTS.md) too.

## Run it

Java 21 or later; the Maven wrapper fetches the rest.

```bash
./mvnw package                                                # tests included
java -jar target/atlas.jar serve --live                       # the last six hours, then every 15 minutes
```

That downloads six hours of the feed, serves the page on http://localhost:8080, and fetches a 290 MB model to fill in the tone. Surges appear after three days. To rebuild the published atlas and every number in the results:

```bash
java -jar target/atlas.jar ingest --from 2025-05-01 --to 2025-05-15   # kept in data/, 2.3 GB with the evaluation's files
java -jar target/atlas.jar score
java -jar target/atlas.jar evaluate reader phantoms focus homes reprints stories tone adjustment
java -jar target/atlas.jar export
```

Every step can be stopped and repeated; finished work is not done twice. The server also answers `/api/stories?country=IND&q=ceasefire&limit=20`.

## Limits

- One slice in eight of a fortnight. Slow stories and short ones are both under-counted.
- GDELT decides what is news. It over-represents English and online outlets, and its entity tags contain errors beyond the ones fixed here.
- Tone is a headline's tone, not a stance toward the country. Coverage of a disaster is negative; the country need not be.
- Story links are loose: judged against GDELT's own event coding, precision is moderate and links across languages remain rare.

## Sources

[GDELT 2.0](https://www.gdeltproject.org/) (free with attribution), country table from [GeoNames](https://www.geonames.org/) (CC BY 4.0), shapes from [Natural Earth](https://www.naturalearthdata.com/) with India's boundary as published by the Survey of India, via [DataMeet](https://github.com/datameet/maps/tree/master/Country) (ODbL / CC BY-SA 2.5, which also covers `vendor/countries.json`), sentiment model [twitter-xlm-roberta-base-sentiment](https://huggingface.co/cardiffnlp/twitter-xlm-roberta-base-sentiment), evaluation sets [NewsMTSC](https://github.com/fhamborg/NewsMTSC) and [SentiNews](https://www.clarin.si/repository/xmlui/handle/11356/1110). Headlines belong to their publishers and link to them.

MIT licence. By [Siddharth Shah](https://www.siddharthgshah.com).
