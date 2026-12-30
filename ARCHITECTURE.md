# Architecture

One Java process, one database file, no services. The same jar fetches, reads, clusters, scores, evaluates and serves.

```mermaid
graph LR
    G[GDELT 2.0 GKG<br/>English and translated] -->|virtual threads| R[Reader<br/>byte cursor]
    R --> P[Reprints<br/>MinHash, LSH]
    P --> S[Stories<br/>online clustering]
    S --> D[(DuckDB)]
    D --> T[Tone<br/>XLM-RoBERTa int8]
    T --> D
    D --> V[Views<br/>attention, surges, adjusted tone]
    V --> W[HTTP server, SSE]
    V --> X[Static export<br/>GitHub Pages]
```

| Package | Holds |
| --- | --- |
| `feed` | Slices of the feed, download, the tab-separated reader, GKG parsing |
| `geo` | Country table, dividing an article between countries, placing outlets |
| `story` | Reprint detection, story clustering, the primitive hash map both use |
| `tone` | The Unigram tokenizer and the ONNX model |
| `stats` | Outlet-adjusted tone, surges |
| `store` | The DuckDB schema and queries |
| `serve` | The two views the page needs, and the server |
| `eval` | Every measurement in [docs/RESULTS.md](docs/RESULTS.md) |

## The parts that needed thought

**Reading.** GKG rows have 27 tab-separated columns and run to tens of kilobytes, of which the atlas needs about a fifth. `Rows` keeps the raw bytes, notes where the tabs are, and decodes only the columns it is asked for.

**Order and recovery.** Slices are fetched and parsed in parallel and folded in time order, because reprints and stories depend on what came before. After each slice the rows are committed, then the clustering state is written to a checkpoint and moved into place. If the process dies between the two, the next run deletes the rows the checkpoint does not know about and repeats the slice. A test kills it at that point and compares the databases.

**Reprints.** GDELT never publishes article text, so the usual text fingerprints are impossible. It does publish the character offset of every theme it finds. The sequence of themes, with the gaps between them, is as good as a fingerprint: it survives a new headline and a different menu around the story. Shingles of that sequence are MinHashed and looked up in 12 bands of 4 rows.

**Stories.** Articles join the most similar open story or start one. GDELT names people, places and organisations in English whatever the source language, so those mentions can match a Turkish report to a Spanish one. Headline words cannot, and must not count against a match across languages, so they are a separate term that only ever adds. An article that mentions almost nothing would match any story about its one country perfectly; a damping constant in the norm makes it bring evidence first. Term frequencies fade with the same 48 hours as the stories.

**Tone.** One 8-bit model reads all languages in process through ONNX Runtime. Its SentencePiece Unigram tokenizer is reimplemented in about a hundred lines and checked against the reference on 155 real headlines in the test suite.

**Whose tone?** Some papers are gloomy about everything, and each country is covered by its own mix of papers. `AdjustedTone` fits outlet effects and country effects together by ridge regression, solved with conjugate gradients so that the matrix is never formed. Intervals resample whole outlets, since a hundred articles from one newsroom are not a hundred opinions.

**Attention.** Domestic coverage says how large a country's press is, so the map counts only outlets based elsewhere, each story text once, and splits an article between the countries it mentions. Outlets are placed by national domain, or by the country they write about most.

**Surges.** A country's share of the day's foreign reports is set against its share of all earlier days. The number shown is not the ratio but the lower end of its 95% interval under a gamma-Poisson model, so three articles about a small island do not outrank a war.

## Decisions

| Choice | Instead of | Because |
| --- | --- | --- |
| Java 21 | Python | The work is a long-running stream with shared state; threads, records and one jar suit it |
| GKG feed | GDELT event table | It carries headlines, languages, offsets and names; the event table is kept for evaluation |
| GDELT's entities | Running NER again | The text is not published, so there is nothing to run it on |
| Online clustering | Topic model | Stories have to exist fifteen minutes after they break, and topics are not stories |
| XLM-RoBERTa | DistilBERT | Better on both labelled sets, by a wide margin outside English |
| DuckDB | PostgreSQL | One analytical reader and writer, one file, nothing to run |
| JDK HTTP server | Spring Boot | Four routes |
| D3 on Natural Earth | A tile map | Country shapes and circles need no tiles, key or usage cap |
| Survey of India boundary | Natural Earth's India | The map shows India as the Government of India does; neighbours are trimmed to that line, and `BoundaryTest` holds it there |

## Questions the first design left open

**Does one story in six languages become six stories?** It did with headline words. Matching on mentions brings some of it together; how much is measured in the results, and it is still the weakest part.

**Is there ground truth for sentiment?** Two public sets fit: NewsMTSC (English news, sentences) and SentiNews (Slovenian news, sentences). The second is a fair test, since the model was tuned on tweets, none of them Slovenian.

**Which Cambridge?** GDELT resolves towns before the data reaches the atlas, and the atlas works at country level, where the question becomes which country an article is about. That is measured against headlines that name exactly one.

## Reuse

Nothing after the reader knows about geopolitics. Another feed needs an `Article` with a time, an outlet, a headline and a list of mentions.
