package com.devicelens.identity.lookup;

import java.util.Optional;

/**
 * One on-demand lookup by IMSI against the operator's HLR/HSS (IDENTITY.md source J). Implementations:
 * an HTTP bridge (a network API gateway can expose SLh / Sh / SRI-for-LCS behind REST) or a direct Diameter peer.
 */
public interface LookupClient {

    /** The MSISDN the subscriber database returns, or empty when it has none (e.g. data-only SIM). */
    Optional<String> msisdnFor(String imsi) throws Exception;

    String method();
}
