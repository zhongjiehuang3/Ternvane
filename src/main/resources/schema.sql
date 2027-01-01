CREATE TABLE IF NOT EXISTS data_sources (
  id VARCHAR(30) PRIMARY KEY, title VARCHAR(180) NOT NULL, url VARCHAR(350) NOT NULL,
  licence VARCHAR(350) NOT NULL, licence_url VARCHAR(350) NOT NULL, cadence VARCHAR(350) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS source_files (
  id @id@, source_id VARCHAR(30) NOT NULL, version_key VARCHAR(240) NOT NULL, url VARCHAR(650) NOT NULL,
  published_on VARCHAR(10) NOT NULL, fetched_at VARCHAR(32) NOT NULL, etag VARCHAR(200),
  sha256 CHAR(64) NOT NULL, file_bytes BIGINT NOT NULL, archive_path VARCHAR(400) NOT NULL,
  status VARCHAR(24) NOT NULL, records_count BIGINT, detail VARCHAR(750),
  UNIQUE(source_id, version_key, sha256)
) @table@;
CREATE TABLE IF NOT EXISTS data_sync_runs (
  id @id@, source_id VARCHAR(30) NOT NULL, slot VARCHAR(50), started_at VARCHAR(32) NOT NULL,
  finished_at VARCHAR(32), status VARCHAR(24) NOT NULL, stage VARCHAR(90) NOT NULL,
  bytes_done BIGINT, bytes_total BIGINT, records_count BIGINT, detail VARCHAR(750), file_id BIGINT
) @table@;
CREATE TABLE IF NOT EXISTS organisations (
  id @id@, identity_key CHAR(64) NOT NULL UNIQUE, name VARCHAR(400) NOT NULL, search_name VARCHAR(400) NOT NULL,
  town VARCHAR(250) NOT NULL, county VARCHAR(250) NOT NULL, town_key VARCHAR(250) NOT NULL,
  county_key VARCHAR(250) NOT NULL, first_seen VARCHAR(10) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS sponsor_snapshots (
  file_id BIGINT PRIMARY KEY, published_on VARCHAR(10) NOT NULL, previous_file_id BIGINT, first_snapshot INTEGER NOT NULL,
  valid INTEGER NOT NULL, fingerprint CHAR(64) NOT NULL, rows_count BIGINT NOT NULL, roster_count BIGINT NOT NULL,
  skilled_count BIGINT NOT NULL, a_skilled_count BIGINT NOT NULL, rating_counts TEXT NOT NULL,
  route_counts TEXT NOT NULL, missing_fields TEXT NOT NULL, measured_at VARCHAR(32) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS sponsor_roster (
  org_id BIGINT NOT NULL, start_on VARCHAR(10) NOT NULL, end_on VARCHAR(10),
  skilled_worker INTEGER NOT NULL, a_worker INTEGER NOT NULL, ratings TEXT NOT NULL, routes TEXT NOT NULL,
  PRIMARY KEY(org_id, start_on)
) @table@;
CREATE TABLE IF NOT EXISTS sponsor_records (
  org_id BIGINT NOT NULL, record_key CHAR(64) NOT NULL, start_on VARCHAR(10) NOT NULL, end_on VARCHAR(10),
  rating VARCHAR(150) NOT NULL, route_name VARCHAR(200) NOT NULL, PRIMARY KEY(org_id, record_key, start_on)
) @table@;
CREATE TABLE IF NOT EXISTS sponsor_status_history (
  id @id@, org_id BIGINT NOT NULL, other_org_id BIGINT, file_id BIGINT NOT NULL,
  event_on VARCHAR(10) NOT NULL, event_type VARCHAR(45) NOT NULL, before_json TEXT, after_json TEXT,
  town VARCHAR(250) NOT NULL, county VARCHAR(250) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS company_profiles (
  company_number VARCHAR(12) PRIMARY KEY, first_seen VARCHAR(10) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS company_profile_history (
  company_number VARCHAR(12) NOT NULL, start_on VARCHAR(10) NOT NULL, end_on VARCHAR(10), file_id BIGINT NOT NULL,
  fingerprint CHAR(64) NOT NULL, company_name VARCHAR(400) NOT NULL, company_status VARCHAR(130) NOT NULL,
  category VARCHAR(200) NOT NULL, incorporated_on VARCHAR(10), dissolved_on VARCHAR(10),
  address_json TEXT NOT NULL, postcode VARCHAR(25) NOT NULL, sic VARCHAR(5) NOT NULL, sic_title VARCHAR(225) NOT NULL,
  sic_json TEXT NOT NULL, accounts_category VARCHAR(130) NOT NULL, accounts_made_up VARCHAR(10), accounts_due VARCHAR(10),
  confirmation_made_up VARCHAR(10), confirmation_due VARCHAR(10), previous_names TEXT NOT NULL,
  PRIMARY KEY(company_number, start_on)
) @table@;
CREATE TABLE IF NOT EXISTS company_sic_history (
  company_number VARCHAR(12) NOT NULL, profile_on VARCHAR(10) NOT NULL, sic VARCHAR(5) NOT NULL,
  sic_title VARCHAR(225) NOT NULL, PRIMARY KEY(company_number, profile_on, sic)
) @table@;
CREATE TABLE IF NOT EXISTS company_identity_matches (
  org_id BIGINT NOT NULL, start_on VARCHAR(10) NOT NULL, end_on VARCHAR(10), company_number VARCHAR(12),
  method VARCHAR(32) NOT NULL, confidence DOUBLE, candidates TEXT NOT NULL, match_version VARCHAR(25) NOT NULL,
  file_id BIGINT, PRIMARY KEY(org_id, start_on)
) @table@;
CREATE TABLE IF NOT EXISTS identity_reviews (
  org_id BIGINT NOT NULL, reviewed_on VARCHAR(10) NOT NULL, reviewed_at VARCHAR(32) NOT NULL,
  company_number VARCHAR(12), note VARCHAR(600), PRIMARY KEY(org_id, reviewed_on)
) @table@;
CREATE TABLE IF NOT EXISTS identity_events (
  id @id@, org_id BIGINT NOT NULL, event_on VARCHAR(10) NOT NULL, event_type VARCHAR(40) NOT NULL,
  text_before VARCHAR(400), text_after VARCHAR(400), file_id BIGINT
) @table@;
CREATE TABLE IF NOT EXISTS financial_reports (
  id @id@, document_key CHAR(64) NOT NULL UNIQUE, source_id VARCHAR(30) NOT NULL,
  company_number VARCHAR(12) NOT NULL, file_id BIGINT NOT NULL, archive_member VARCHAR(550) NOT NULL,
  available_on VARCHAR(10) NOT NULL, filing_from VARCHAR(10), filing_to VARCHAR(10), filed_on VARCHAR(10),
  period_start VARCHAR(10), period_end VARCHAR(10) NOT NULL, scope VARCHAR(18) NOT NULL, currency VARCHAR(5) NOT NULL,
  document_sha CHAR(64) NOT NULL, revision VARCHAR(32), reporting_role VARCHAR(16) NOT NULL,
  parser_version VARCHAR(24) NOT NULL, provenance TEXT NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS financial_metrics (
  report_id BIGINT PRIMARY KEY, revenue DOUBLE, gross_profit DOUBLE, operating_profit DOUBLE, pre_tax_profit DOUBLE,
  net_profit DOUBLE, assets DOUBLE, fixed_assets DOUBLE, current_assets DOUBLE, cash DOUBLE, liabilities DOUBLE,
  current_liabilities DOUBLE, noncurrent_liabilities DOUBLE, net_assets DOUBLE, equity DOUBLE,
  employees DOUBLE, wages DOUBLE, pension DOUBLE, social_security DOUBLE, staff_costs DOUBLE
) @table@;
CREATE TABLE IF NOT EXISTS salary_metrics (
  report_id BIGINT PRIMARY KEY, average_wage DOUBLE NOT NULL, method_version VARCHAR(25) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS accounts_scans (
  file_id BIGINT NOT NULL, target_hash CHAR(64) NOT NULL, scanned_on VARCHAR(32) NOT NULL,
  entries_count BIGINT NOT NULL, selected_count BIGINT NOT NULL, parsed_count BIGINT NOT NULL,
  skipped_count BIGINT NOT NULL, reports_count BIGINT NOT NULL, PRIMARY KEY(file_id, target_hash)
) @table@;
CREATE TABLE IF NOT EXISTS risk_events (
  id @id@, org_id BIGINT NOT NULL, risk_type VARCHAR(40) NOT NULL, opened_on VARCHAR(10) NOT NULL,
  closed_on VARCHAR(10), evidence_json TEXT NOT NULL, version_key VARCHAR(25) NOT NULL, UNIQUE(org_id, risk_type, opened_on)
) @table@;
CREATE TABLE IF NOT EXISTS daily_market_metrics (
  observed_on VARCHAR(10) PRIMARY KEY, snapshot_file_id BIGINT NOT NULL, calculated_at VARCHAR(32) NOT NULL,
  metrics_version VARCHAR(25) NOT NULL, payload TEXT NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS industry_metrics (
  observed_on VARCHAR(10) NOT NULL, sic VARCHAR(12) NOT NULL, title VARCHAR(225) NOT NULL,
  population BIGINT NOT NULL, additions BIGINT, exits BIGINT, matched BIGINT, payload TEXT,
  PRIMARY KEY(observed_on, sic)
) @table@;
CREATE TABLE IF NOT EXISTS geographic_metrics (
  observed_on VARCHAR(10) NOT NULL, dimension_key VARCHAR(8) NOT NULL, place_key VARCHAR(250) NOT NULL,
  label VARCHAR(250) NOT NULL, population BIGINT NOT NULL, additions BIGINT, exits BIGINT, payload TEXT,
  PRIMARY KEY(observed_on, dimension_key, place_key)
) @table@;
CREATE TABLE IF NOT EXISTS employer_scores (
  org_id BIGINT PRIMARY KEY, observed_on VARCHAR(10) NOT NULL, model_version VARCHAR(24) NOT NULL,
  score DOUBLE NOT NULL, coverage DOUBLE NOT NULL, tier VARCHAR(18) NOT NULL, rank_position INTEGER NOT NULL, payload TEXT NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS employer_score_history (
  org_id BIGINT NOT NULL, observed_on VARCHAR(10) NOT NULL, model_version VARCHAR(24) NOT NULL,
  score DOUBLE NOT NULL, coverage DOUBLE NOT NULL, tier VARCHAR(18) NOT NULL, rank_position INTEGER NOT NULL,
  payload TEXT NOT NULL, PRIMARY KEY(org_id, observed_on, model_version)
) @table@;
CREATE TABLE IF NOT EXISTS daily_intelligence_reports (
  observed_on VARCHAR(10) NOT NULL, revision INTEGER NOT NULL, generated_at VARCHAR(32) NOT NULL,
  snapshot_file_id BIGINT, report_json TEXT NOT NULL, PRIMARY KEY(observed_on, revision)
) @table@;
CREATE TABLE IF NOT EXISTS data_quality_metrics (
  measured_on VARCHAR(10) NOT NULL, metric_key VARCHAR(75) NOT NULL, measured_at VARCHAR(32) NOT NULL,
  value_number DOUBLE, detail VARCHAR(300), PRIMARY KEY(measured_on, metric_key)
) @table@;
CREATE TABLE IF NOT EXISTS system_settings (
  setting_key VARCHAR(110) PRIMARY KEY, setting_value VARCHAR(800) NOT NULL, updated_at VARCHAR(32) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS watchlists (
  viewer_hash CHAR(64) NOT NULL, org_id BIGINT NOT NULL, added_at VARCHAR(32) NOT NULL, PRIMARY KEY(viewer_hash, org_id)
) @table@;
CREATE TABLE IF NOT EXISTS api_cache (
  resource_key VARCHAR(150) PRIMARY KEY, status_code INTEGER NOT NULL, stored_at VARCHAR(32) NOT NULL, payload TEXT NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS admin_commands (
  id @id@, command_type VARCHAR(24) NOT NULL, arguments TEXT, queued_at VARCHAR(32) NOT NULL,
  finished_at VARCHAR(32), command_status VARCHAR(24) NOT NULL, outcome VARCHAR(500)
) @table@;
CREATE TABLE IF NOT EXISTS wage_distributions (
  observed_on VARCHAR(10) PRIMARY KEY, distribution @longtext@ NOT NULL
) @table@;

CREATE TABLE IF NOT EXISTS market_index (
  id BIGINT PRIMARY KEY, name VARCHAR(400) NOT NULL, search_name VARCHAR(400) NOT NULL, first_seen VARCHAR(10) NOT NULL,
  town VARCHAR(250) NOT NULL, county VARCHAR(250) NOT NULL, town_key VARCHAR(250) NOT NULL, county_key VARCHAR(250) NOT NULL,
  start_on VARCHAR(10) NOT NULL, a_worker INTEGER NOT NULL, skilled_worker INTEGER NOT NULL, ratings TEXT NOT NULL, routes TEXT NOT NULL,
  company_number VARCHAR(12), method VARCHAR(32), confidence DOUBLE, company_name VARCHAR(400), company_status VARCHAR(130),
  sic VARCHAR(5), sic_title VARCHAR(225), profile_on VARCHAR(10), file_id BIGINT, accounts_due VARCHAR(10), confirmation_due VARCHAR(10)
) @table@;

CREATE TABLE IF NOT EXISTS industry_locations (
  observed_on VARCHAR(10) PRIMARY KEY, payload @longtext@ NOT NULL
) @table@;

CREATE TABLE IF NOT EXISTS accounts_batches (
  target_hash CHAR(64) PRIMARY KEY, batch_id BIGINT NOT NULL, parser_version VARCHAR(30) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS accounts_targets (
  company_number VARCHAR(12) PRIMARY KEY, first_batch BIGINT NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS employer_demands (
  id @id@, source_id VARCHAR(30) NOT NULL, reference_key VARCHAR(175) NOT NULL,
  org_id BIGINT, organisation VARCHAR(300) NOT NULL, kind VARCHAR(16) NOT NULL,
  sector VARCHAR(40) NOT NULL, tag VARCHAR(64) NOT NULL, title VARCHAR(450) NOT NULL,
  source_url VARCHAR(360) NOT NULL, published_at VARCHAR(32) NOT NULL,
  deadline VARCHAR(32), first_seen VARCHAR(10) NOT NULL, observed_on VARCHAR(10) NOT NULL,
  last_seen VARCHAR(10) NOT NULL, closed_on VARCHAR(10), close_reason VARCHAR(25),
  fingerprint CHAR(64) NOT NULL, evidence TEXT, event_kind VARCHAR(12) NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS demand_monthly (
  month_key VARCHAR(7) NOT NULL, kind VARCHAR(16) NOT NULL, sector VARCHAR(40) NOT NULL,
  additions BIGINT NOT NULL, revisions BIGINT NOT NULL, withdrawals BIGINT NOT NULL,
  PRIMARY KEY(month_key,kind,sector)
) @table@;
CREATE TABLE IF NOT EXISTS storage_daily (
  observed_on VARCHAR(10) PRIMARY KEY, measured_at VARCHAR(32) NOT NULL,
  data_bytes BIGINT NOT NULL, index_bytes BIGINT NOT NULL, archive_bytes BIGINT NOT NULL,
  free_bytes BIGINT NOT NULL, reserve_bytes BIGINT NOT NULL, warning_bytes BIGINT NOT NULL,
  alert_level VARCHAR(12) NOT NULL, actions TEXT NOT NULL
) @table@;
CREATE TABLE IF NOT EXISTS hiring_boards (
  source_id VARCHAR(30) PRIMARY KEY, org_id BIGINT NOT NULL, company_number VARCHAR(12) NOT NULL,
  employer VARCHAR(180) NOT NULL, provider VARCHAR(16) NOT NULL, slug VARCHAR(90) NOT NULL,
  discovered_by VARCHAR(40) NOT NULL, discovered_on VARCHAR(10) NOT NULL,
  UNIQUE(provider,slug)
) @table@;

CREATE TABLE IF NOT EXISTS hiring_scan (
  org_id BIGINT PRIMARY KEY, company_number VARCHAR(12) NOT NULL, name_key VARCHAR(60) NOT NULL,
  hints TEXT NOT NULL, priority INTEGER NOT NULL, due_at VARCHAR(32) NOT NULL,
  checked_on VARCHAR(10), scan_state VARCHAR(12) NOT NULL
) @table@;
