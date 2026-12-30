# Results

Study window: 1 to 14 May 2025, both GDELT streams, one 15-minute slice every two hours (336 slices). Choices about places and stories were made on the first week and are reported on the second. Every table is written by `atlas evaluate <name>` to [`results/`](results).

## Volume

606,260 articles from 14,324 outlets in 64 languages; 541,188 distinct texts; 472,406 articles placed in at least one country; 404,920 stories. Reading, reprint detection, clustering and storage took 4.8 minutes on an 8-thread laptop running on battery, downloads excluded.

`evaluate reader`: the byte-level reader handles 231 MB/s on one thread against 164 MB/s for `BufferedReader` and `split`, on the same 15,056 rows. The gain is 41%, less than hoped: the JDK's own path is good.

## Countries that only the translation mentions

`evaluate phantoms`. GDELT translates articles before looking for places, and some translations invent a country.

| Language | Country | Articles naming it | The same in other languages |
| --- | --- | --- | --- |
| Japanese | Thailand | 20.9% of 3,080 | 0.6% |
| Spanish | Sweden | 14.1% of 61,763 | 0.0% |
| Thai | Ireland | 7.9% of 1,645 | 0.3% |
| Bosnian | Ireland | 6.2% of 1,492 | 0.3% |
| Urdu | Mali | 4.2% of 1,152 | 0.2% |
| Thai | South Africa | 3.7% of 1,645 | 0.2% |

Spanish *ante* ("before") becomes "suede", which the geocoder knows as French for Sweden. Before the fix Sweden ranked eleventh in the world for foreign attention. The other five were found by looking for names far more common in one language than in all others; their cause is inferred, not proven. Dropping them loses genuine bare mentions too, but named towns still count.

## Which country is an article about?

`evaluate focus`. English articles whose headline names exactly one country, that country being the answer; mentions within the headline are hidden from the method. Share placed correctly:

| Method | Week 1 (5,594) | Week 2 (6,684) |
| --- | --- | --- |
| First mention | 72.1% | 70.4% |
| Most mentions | 72.2% | 70.5% |
| Half-life 200 | 69.5% | 66.5% |
| Half-life 400 | 71.7% | 69.5% |
| Half-life 800 | 72.7% | 70.7% |
| Half-life 1600 | 72.4% | 70.9% |
| Half-life 3200 | 71.9% | 70.8% |

Weighting early mentions helps, but by less than a point over simply counting. The half-life of 800 characters was the best in week 1; 1,600 would have been marginally better in week 2.

`evaluate homes`: outlets without a national domain are placed in the country they write about most. On outlets where the domain gives the answer, the guess is right for 97% of 3,232.

## Reprints

`evaluate reprints`. The detector sees theme offsets only, never headlines, so headlines can check it.

| Check | Result |
| --- | --- |
| Articles that repeat an earlier text | 10.7% |
| Near-certain reprints found (same day, same long headline, same length), English | 80% of 5,711 |
| The same, translated languages | 82% of 3,303 |
| Detected pairs with the identical headline | 61% |
| Detected pairs sharing at least half their headline words | 90% |

A first version abstained below 12 shingles and found only 65%; almost every miss was a short article. Lowering the minimum to 5 cost no measurable precision.

## Stories

`evaluate stories`. GDELT's event coder links articles that report the same coded event, which gives 13,761 and 13,646 linked articles on three days of each week. For each article: of the others in its story, how many share its event (precision), and of the others that share its event, how many are in its story (recall).

Week 2, each method at the settings that did best in week 1:

| Method | Precision | Recall | F1 | Recall across languages |
| --- | --- | --- | --- | --- |
| Headline words only (threshold 0.30) | 0.370 | 0.118 | 0.179 | 0.003 |
| Names of people, places, organisations (threshold 0.35) | 0.298 | 0.161 | 0.209 | 0.035 |
| Names and themes (threshold 0.35) | 0.308 | 0.178 | 0.226 | 0.048 |
| Names, themes and words, no damping (threshold 0.55) | 0.330 | 0.182 | 0.234 | 0.032 |
| Names, themes and words, damping 100 (threshold 0.45) | 0.305 | 0.196 | 0.239 | 0.040 |
| Names, themes and words, damping 300 (threshold 0.45) | **0.403** | **0.169** | **0.238** | **0.018** |
| Names, themes and words, damping 600 (threshold 0.35) | 0.341 | 0.186 | 0.241 | 0.030 |

- Mentions carry stories across languages; headline words cannot.
- Words added to mentions as a bonus beat either alone.
- The damped variants are tied on F1. The one in use (bold) led week 1 by a hair and is kept for its precision. The price is cross-language recall, about half of what the looser settings reach.
- On the page, damping is the difference between news and noise. Without it, horoscopes and unrelated city news pooled into fortnight-long "stories" about Italy or Britain.
- The scores are low in absolute terms. Part of that is the yardstick: the coder links articles through one extracted sentence, often background. Part of it is real, and links across languages remain rare.

## Tone

`evaluate tone`. Against people's labels:

| Set | Sentences | AUC, positive against negative | Macro F1 | Accuracy | Always the commonest class |
| --- | --- | --- | --- | --- | --- |
| English, NewsMTSC | 725 | 0.869 | 0.597 | 61.5% | 39.7% |
| Slovenian, SentiNews | 2,980 | 0.810 | 0.455 | 55.1% | 56.5% |

The model separates good news from bad well, but uses "neutral" differently from the annotators; on Slovenian its accuracy is slightly below always answering neutral. The atlas therefore uses the continuous score and never the class.

A multilingual DistilBERT, the first plan, was compared once while choosing: AUC 0.797 and 0.681, macro F1 0.400 and 0.258. That comparison is not part of the command.

## Correcting tone for the outlet

`evaluate adjustment`, on the headlines of all 416,380 located articles that are not reprints, from 13,483 outlets, and, as a check, on GDELT's own dictionary tone for the bodies of the same articles.

| | Headline model | GDELT dictionary |
| --- | --- | --- |
| Articles | 416,380 | 416,380 |
| Held-out variance explained, country means only | 3.9% | 7.5% |
| Held-out variance explained, outlet and country effects (best penalties) | 9.9% | 14.4% |
| Agreement between two halves of the world's outlets, plain average | 0.852 | 0.893 |
| The same, country effects without outlet effects | 0.867 | 0.909 |
| The same, corrected | 0.896 | 0.936 |
| Random splits, of 20, on which the corrected figure beats both | 20 | 20 |

Knowing the outlet multiplies what can be predicted about a held-out article by two and a half, though most of a headline's tone remains its own. For agreement, the world's outlets are split at random into two halves and every country with enough articles is scored from each: a measure of the country, rather than of its reporters, should come out the same twice. The country penalty alone steadies thinly covered countries and brings part of the gain, so it is shown separately; the outlet effects add the rest.

The penalties, 10 for outlets and 30 for countries, were chosen on held-out prediction for the headline model when an even sample of 61,440 headlines had been scored. On the full set a country penalty of 3 does as well (a difference of 0.0001), so they were left alone. Lighter ones (3 and 3), tried first, gave no gain in agreement on that sample (0.838 against 0.844 for the plain average).

## Not measured

- Whether the surges are the right ones. They match the events of those days, but there is no list to score against. The interval treats reports as independent; reports of one event are not, so it is somewhat too confident.
- Bias from sampling every two hours, and from GDELT's choice of outlets.
