`tdx_quote` and `tdx_quote_collateral.json` are the sample Intel TDX quote and its
collateral from [dcap-qvl](https://github.com/Phala-Network/dcap-qvl) 0.7.1 (`sample/`,
MIT License, Copyright (c) 2026 Phala Network), as the desktop's `voxagent-client` tests
use them. `dstack_quote_report.json` is a dstack `GetQuote` reply from
[dstack](https://github.com/Dstack-TEE/dstack) (`dstack/verifier/fixtures/quote-report.json`,
CC0-1.0). They let `TdxTest` run against real quotes without a network.
