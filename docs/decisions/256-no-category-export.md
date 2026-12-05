# 256: the "no category" marks in the data export zip

## What and why

The by-hand "No category (rules leave it alone)" marks of #144 (`transaction_no_category`) are now `no_category_marks.csv`, the 45th and last entry of
the zip. In `transactions.csv` a marked transaction has an empty `category`, the same as one no rule matched; the file says the owner chose it.

## Decisions

- **A new file, not a column**, because the contract only ever adds columns at the end of a file and a mark is its own stored row (decision 144 made
  it its own table). `transaction_id` and `set_at`, ordered by `transaction_id`, like `review_skips.csv`.
- **`category_choices.csv` is unchanged**: its `category_id` is a real category and stays that way.
- **Backwards compatible**: a new entry at the end; contract stays at version 1. The pinned entry count in `DataExportTest` follows (39); no assertion
  was loosened.
