package com.atlascommerce.platform;

import java.util.List;

/** Something whose numbers operators want to see. Every bean of this type appears in Grafana. */
public interface Measured {

  List<Measurement> measurements();
}
