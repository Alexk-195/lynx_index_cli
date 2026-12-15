# Index size — where the bytes are and what moves them (ticket 2680)

Reference for the on-disk size of a lynx index. Measured with Meilisearch 1.50.0, default settings. (The measured documents still carried an experimental `symbols` field; it was rejected and reverted, ticket 2650.)
Numbers, candidate table and decisions: ticket 2680.

## Components

SQLite (`lynx.db`) is small: opencv 38.5 MB (elements 30 MB, chunks 3.6 MB, FTS5 trigram filename index 2.4 MB, nodes 2.2 MB),
narrativeqa 3.3 MB. `chunks` stores byte ranges only, no text. Chunk text exists only in Meilisearch documents and in the raw files.

Meilisearch, share of the used size (opencv 783 MB / narrativeqa 1,002 MB):

| database | opencv | narrativeqa | driven by |
|---|---|---|---|
| `word-pair-proximity-docids` | 35% | 41% | `proximityPrecision` (`byWord`) and the `proximity` rule |
| `documents` | 28% | 34% | document size and LMDB page packing |
| `field-id-docid-facet-strings`, `-f64s`, `facet-id-*` | 12.7% | 10.3% | filterable and sortable attributes |
| `word-prefix-*` | 8% | 4% | `prefixSearch` |
| `word-position-docids` | 8% | 5% | `attribute` ranking rule |
| `word-docids`, `word-field-id-docids` | 7% | 5% | searchable attributes |

## Rules of thumb (measured)

- `usedDatabaseSize` is smaller than `data.mdb` on disk after bulk loads (freed pages). `POST /indexes/<uid>/compact` brings the file
  down to the used size in seconds (-16% to -41%). Since ticket 2790 `index_push` and large `refresh` pushes do this automatically
  and `index_compact` does it on demand; `status` shows file and used size.
- The `documents` database packs one LMDB value of about 1.4 KB or more per 4 KB page on a bulk load: removing about 80 bytes per document
  (three unused fields) cut narrativeqa documents from 337 MB to 185 MB. Keep stored fields to what is read.
- `proximityPrecision: byAttribute` removes the proximity database (-35% to -41%) and halves indexing time, at a hit@1/MRR cost
  of about 0.015 to 0.02. `prefixSearch: disabled` gives -7% for a 0.005 loss in agent_keywords hit@5.
- Chunk overlap pays for itself (no overlap: -8.5% size, code keywords hit@1 -0.06). Chunk size x2 gives -21% with neutral retrieval; x4 loses
  prose hit@1.
- No effect on size: `displayedAttributes`, typo tolerance, `facetSearch`. Typo tolerance off hurts retrieval badly.
- Dropping `filename` or `path` from `searchableAttributes` saves under 2% and loses hit@1.
