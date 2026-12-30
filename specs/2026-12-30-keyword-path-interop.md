# Keyword path interoperability

## Problem and expected behavior

Some metadata writers emit hierarchical paths and also flatten every path level into compatibility keywords. Importing the union can introduce separate tag assignments that the writer did not explicitly assign. The expected result is the explicit hierarchy plus genuinely independent flat keywords.

## Design

For ChromaForge metadata, its hierarchical list includes all assigned paths (including standalone flat keywords) whenever there is a hierarchy. In this particular representation, matching flat hierarchy levels are compatibility copies unless separately present as explicit paths. Keep the explicit paths and unrelated flat keywords. When the writer or representation is unknown, preserve existing union behavior. Preserve TagsList precedence. This narrow policy avoids repeating the flat-keyword loss described in issue #406. No existing tag records are cleaned up by this change.

## Compatibility and review

No schema, permission or API changes. Older clients and stock Immich remain compatible. Reverting restores the previous import behavior. Review requested on whether this writer-specific normalization belongs in Gallery or the base application. The matching representation may be ambiguous in mixed-writer metadata; no global heuristic is proposed.

## Testing

Unit cases cover hierarchy, explicit standalone keywords, unrelated flat keywords, unknown writers, flat-only metadata and escaped separators. A corresponding candidate passed native-module synthetic checks against v6.0.1. The main-based draft still requires full build/typecheck and upstream test execution, and actual file-format round trips.
