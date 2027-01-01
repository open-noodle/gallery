# Auto-add photos by person in a shared space

The web, iOS and Android apps offer one private rule per account and space. A person belongs to the uploader's personal library. The space's own recognition setting only controls what happens after a photo is shared. The feature is off by default. Set GALLERY_SPACE_PERSON_AUTO_ADD=true on API and microservices workers together. Disabling it and restarting the workers pauses active rules. An explicit resume starts a new upload window.

## Consent and access

The space toolbar places the action beside Add photos. Choosing a profile alone never grants access. The default is **New photos only**. Selecting **Existing and new photos** and pressing Enable or Save also authorizes one import. Neither option requires manual photo selection. Members can see the full image and associated Live Photo motion. Recognition errors can expose unrelated people in a frame. The warning names the destination before confirmation.

| Actor                            | Own settings and people | Own matches and decisions | New uploads and existing import | Another user's rule |
| -------------------------------- | ----------------------- | ------------------------- | ------------------------------- | ------------------- |
| Owner                            | Yes                     | Yes                       | Yes                             | No                  |
| Editor                           | Yes                     | Yes                       | Yes                             | No                  |
| Viewer                           | No                      | No                        | No                              | No                  |
| Non-member                       | No                      | No                        | No                              | No                  |
| Server admin outside the space   | No                      | No                        | No                              | No                  |
| Unknown role or inactive account | No                      | No                        | No                              | No                  |

Only personal sessions can manage rules. Reject API keys and shared links. Check current membership and its creation ID inside each write transaction. Membership loss, a revoked role, a hidden or deleted profile, or conversion to a pet invalidates pending authorizations. A stale expectedRevision conflicts. Pausing, deleting or replacing a rule never retracts a published photo. Removing the direct space link leaves a terminal decision. Rejected photos stay excluded.

## Delivery and eligibility

- New photos require an automatic server assignment to a visible face on an asset uploaded after the rule's database timestamp. Record the face update ID with that assignment in the same transaction. Capture before any optional downstream space matching. Manual tagging, identity merging and reprocessing old uploads do not count as new uploads.
- PUT on /shared-spaces/{spaceId}/person-auto-add accepts an optional includeExisting boolean in automatic mode. A true value captures one eligible face per existing photo in a single database statement inside the activation transaction. It uses the library preview predicate and stores only matching IDs, face versions and the rule revision in the outbox. The snapshot can include manually assigned faces. A later match on an old upload needs another explicit import. New uploads follow the usual path while the import runs.
- The worker rechecks the rule, membership, photo, face and version before each publication. Restrict both paths to the member's active, online, internal timeline images without stacks. Verify any motion component. Skip existing space grants, including albums hidden from the timeline. Never expand a stack or accept a partner's photo. Each successful addition creates one normal shared_space_asset link, activity and decision atomically. If the space recognizes faces, queue processing for the exact link creation ID.
- The dispatcher leases a bounded set of outbox events. Each completed evaluation can dispatch another ready event. The scheduled sweep recovers work after restarts and queue failures. Existing uploads continue after the browser closes. The optional existingRemaining value counts outstanding checks, so it can include a photo that becomes ineligible before publication.

## Compatibility and rollback

Older Gallery clients receive ordinary shared photos through the existing sync streams. Stock Immich clients keep their standard owner view. The web and native apps hide the action without spacePersonAutoAdd and omit the import option and field unless the rule response advertises supportsIncludeExisting. An older client omitting includeExisting never authorizes an import. Existing private review rules still allow manual approval and rejection on the web. Resuming preserves the mode, and switching to automatic requires explicit confirmation.

The native apps use the space menu and the same access check as adding photos. The picker searches the server's paginated personal profiles. The selection and rule revision live only for the open sheet. A failed write requires reloading the current rule before trying again. The server continues an opted-in import after the sheet closes, and shared photos arrive through normal sync.

The original migration keeps its deployed name. A separate migration extends the outbox for existing photos. Finish or pause imports before reverting it. Drain outstanding space face matching before reverting the original migration. It archives the rules and decisions in a restricted schema. Reapplying restores eligible memberships on pause with fresh revisions and keeps terminal decisions. Stale events cannot authorize publication. The full return to Immich removes both active and archived fork objects.
