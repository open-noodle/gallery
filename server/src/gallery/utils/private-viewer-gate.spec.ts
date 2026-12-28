// Static guard for private mode (specs/2026-12-27-private-mode-design.md, "Who may see or act on a private photo").
// A read that takes a viewer and is given none applies the strict form: no private photo, for anyone. That is right
// where the result goes to everyone or to other people, and wrong where the caller is processing (a job, which passes
// `PROCESSING`) or answering a request (which passes `privateViewer(auth)`): there it hides the owner's photos from
// the job or from the unlocked owner, silently. Nothing in the types tells the two apart, so this gate lists every
// call in server/src that leaves the viewer out, each with its reason. A new one fails until it is either given the
// viewer it means or added here with a reason.
//
// What counts as leaving it out: a parameter typed with `PrivateViewer`, or an options object whose type has a
// `privateViewer` property, given no argument (or `undefined`); an object literal for such a type that does not set it
// (spreads count as passing it on); and a variable for such a type whose own type has no `privateViewer`, so the field
// can only arrive at run time. It reads the program with the TypeScript checker, so a call is matched to the
// declaration it really resolves to. A call is keyed by its function and callee, the second such call in one function
// with `#2`, and so on.
import { join, relative } from 'node:path';
import ts from 'typescript';
import { describe, expect, it } from 'vitest';
import { serverProgram, syntheticProgram } from 'test/gallery/server-program.js';

const SERVER_ROOT = process.cwd();

/** The reasons; "case 3" is the third row of the design's table under "Who may see or act on a private photo". */
const REASON = {
  forEveryone:
    'case 3: the result is shown to everyone (a stored cover or face, a shared value on a Space or album), so it never holds a private photo',
  forOthers:
    'case 3: the result goes only to people who are not the owner (other users’ phones, link visitors, push recipients)',
  stackMembersUnread: 'the viewer narrows only the stack members of the photo, which this caller does not read',
  resultUnread: 'the viewer shapes only the rows returned, which this caller does not read',
  optionIgnored: 'the method takes the option for its siblings but does not read it',
  viewerElsewhere: 'an optional override left out: the viewer reaches the query through another argument',
  phoneStreams:
    'case 3 for phones: the album and Space streams send no private photo to anyone, its owner included, because today’s apps cannot hide one (until PR 4)',
  phoneStacks:
    'case 3 for phones: stacks are drawn as a locked viewer sees them, the owner’s phone included, because a phone is never unlocked (until PR 4)',
  adminLikeLocked:
    "case 3 for the admin's face repair console: it leaves out every private photo where it leaves out the Locked Folder (reviewableAssetVisibility), never laxer and never stricter",
} as const;

const ALLOWED: Record<string, string> = {
  'src/gallery/repositories/access.repository.ts::AssetPrivateAccess.getPrivatePushRecipients -> getDeniedIds':
    REASON.forOthers,
  'src/gallery/utils/access-private.ts::unhiddenAssetIds -> getDeniedIds': REASON.forEveryone,
  'src/gallery/utils/album-private.ts::albumCoverForEveryone -> getCoverStandIns': REASON.forEveryone,
  'src/gallery/utils/album-private.ts::withoutPrivateLinkAssets -> getDeniedIds': REASON.forOthers,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.bulkAddUserAssets -> notPrivateWhere':
    REASON.forEveryone,
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.deleteSpacePeopleSeenOnlyOn -> spacePersonNotOnlyPrivate':
    REASON.phoneStreams,
  'src/gallery/services/gallery-stack.service.ts::GalleryStackService.onAssetsTrash -> update': REASON.resultUnread,
  'src/gallery/services/rule-memory.service.ts::RuleMemoryService.createRuleMemories -> create': REASON.resultUnread,
  'src/gallery/repositories/space-people-sync.repository.ts::SharedSpacePersonSync.getBackfill -> hiddenSpacePersonCounts':
    REASON.phoneStreams,
  'src/gallery/repositories/space-people-sync.repository.ts::SharedSpacePersonSync.getBackfill -> spacePersonNotOnlyPrivate':
    REASON.phoneStreams,
  'src/gallery/repositories/space-people-sync.repository.ts::SharedSpacePersonSync.getUpserts -> hiddenSpacePersonCounts':
    REASON.phoneStreams,
  'src/gallery/repositories/space-people-sync.repository.ts::SharedSpacePersonSync.getUpserts -> spacePersonNotOnlyPrivate':
    REASON.phoneStreams,
  'src/gallery/utils/person-display-name.ts::personDisplayName -> notPrivateSql': REASON.adminLikeLocked,
  'src/repositories/face-repair-scan.repository.ts::FaceRepairScanRepository.getScanFlaggedFaces -> notPrivateWhere':
    REASON.adminLikeLocked,
  'src/repositories/face-repair-scan.repository.ts::FaceRepairScanRepository.getScanFlaggedFacesForPersons -> notPrivateWhere':
    REASON.adminLikeLocked,
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.countEligibleFaces -> notPrivateWhere':
    REASON.adminLikeLocked,
  // The person search's named-profile step: an inherited name, like the console's other reads, skips Locked photos.
  'src/repositories/face-repair.repository.ts::resolvedBase -> notPrivateWhere': REASON.adminLikeLocked,
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.getClusterFacePage -> notPrivateWhere':
    REASON.adminLikeLocked,
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.getEligibleFaceIdsForPerson -> notPrivateWhere':
    REASON.adminLikeLocked,
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.getEligibleFacePage -> notPrivateWhere':
    REASON.adminLikeLocked,
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.streamEligibleFaces -> notPrivateWhere':
    REASON.adminLikeLocked,
  'src/gallery/utils/asset-update-hooks.ts::beforeAssetUpdate -> getById': REASON.stackMembersUnread,
  'src/gallery/utils/backend-media-server.ts::BackendMediaServer.discardUnsavedUpload -> getById':
    REASON.stackMembersUnread,
  'src/gallery/utils/person-private.ts::spacePersonSyncFaceId -> spacePersonFaceIdFor': REASON.phoneStreams,
  'src/gallery/utils/private-outbound.ts::isPrivateForOthers -> getDeniedIds': REASON.forOthers,
  'src/gallery/utils/private-sync.ts::privateOwnerSyncAsset -> stackFolded': REASON.phoneStacks,
  'src/gallery/utils/private-sync.ts::spaceSyncGate -> notPrivateFor': REASON.forOthers,
  'src/gallery/utils/private-sync.ts::syncNotPrivate -> notPrivateFor': REASON.forOthers,
  'src/gallery/utils/stack-stand-in.ts::isShownStackPrimary -> shownStackPrimary': REASON.phoneStacks,
  'src/gallery/utils/stack-stand-in.ts::isShownStackPrimary -> stackFolded': REASON.phoneStacks,
  'src/gallery/utils/stack-stand-in.ts::syncAssetStackId -> stackFolded': REASON.phoneStacks,
  'src/gallery/utils/stack-stand-in.ts::syncStackColumns -> shownStackPrimary': REASON.phoneStacks,
  'src/gallery/utils/stack-stand-in.ts::syncStackShown -> stackFolded': REASON.phoneStacks,
  'src/repositories/asset.repository.ts::AssetRepository.update -> getById': REASON.stackMembersUnread,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLastAssetAddedAt -> notPrivateWhere':
    REASON.forEveryone,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLastAssetAddedAt -> notPrivateWhere #2':
    REASON.forEveryone,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLastAssetAddedAt -> notPrivateWhere #3':
    REASON.forEveryone,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLastAssetAddedAt -> notPrivateWhere #4':
    REASON.forEveryone,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPersonalThumbnailForSpacePerson -> notPrivateWhere':
    REASON.forEveryone,
  'src/services/asset.service.ts::AssetService.findOrFail -> getById': REASON.stackMembersUnread,
  'src/services/asset.service.ts::AssetService.handleAssetDeletion -> update': REASON.resultUnread,
  'src/services/asset.service.ts::AssetService.removeAssetEdits -> getById': REASON.stackMembersUnread,
  'src/services/classification.service.ts::ClassificationService.handleClassify -> getById': REASON.stackMembersUnread,
  'src/services/integrity.service.ts::IntegrityService.deleteIntegrityReport -> getById': REASON.stackMembersUnread,
  'src/services/job.service.ts::JobService.onDone -> getById': REASON.stackMembersUnread,
  'src/services/memory.service.ts::MemoryService.addAssets -> update': REASON.resultUnread,
  'src/services/memory.service.ts::MemoryService.createBirthdayMemories -> create': REASON.resultUnread,
  'src/services/memory.service.ts::MemoryService.createOnThisDayMemories -> create': REASON.resultUnread,
  'src/services/memory.service.ts::MemoryService.removeAssets -> update': REASON.resultUnread,
  'src/services/metadata.service.ts::MetadataService.applyMotionPhotos -> getById': REASON.stackMembersUnread,
  'src/services/metadata.service.ts::MetadataService.applyTaggedFaces -> getDistinctNames': REASON.optionIgnored,
  'src/services/person.service.ts::PersonService.createFace -> getById': REASON.stackMembersUnread,
  'src/services/shared-space.service.ts::SharedSpaceService.createSpaceAssetFace -> getById': REASON.stackMembersUnread,
  // Hidden from everyone: stored on the deleted person's activity, which every member reads.
  'src/services/shared-space.service.ts::SharedSpaceService.deleteSpacePerson -> getSpacePeopleHiddenFor':
    REASON.forEveryone,
  'src/services/shared-space.service.ts::SharedSpaceService.getSpaceAssetFaces -> getById': REASON.stackMembersUnread,
  'src/utils/asset.util.ts::onBeforeLink -> getById': REASON.stackMembersUnread,
  'src/utils/asset.util.ts::onBeforeUnlink -> getById': REASON.stackMembersUnread,
  'src/utils/shared-link-space-tether.ts::sharedLinkAssetNotPrivate -> notPrivateFor': REASON.forOthers,
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumSync.getUpserts -> albumCoverFor':
    REASON.phoneStreams,
  'src/gallery/utils/cover-stand-in.ts::spaceCoverForSync -> chosenOrStandIn': REASON.phoneStreams,
  'src/gallery/utils/cover-stand-in.ts::spaceCoverForSync -> notPrivateFor': REASON.phoneStreams,
  'src/gallery/utils/cover-stand-in.ts::spaceCropForSync -> coverHidden': REASON.phoneStreams,
  'src/repositories/sync.repository.ts::AlbumSync.getUpserts -> albumCoverFor': REASON.phoneStreams,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsAvailability -> scope':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.computeSearchOptions -> scoped':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.computeSearchOptions -> scoped #2':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.computeSearchOptions -> scoped #3':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.computeSearchOptions -> scoped #4':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.computeSearchOptions -> scoped #5':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.computeSearchOptions -> scoped #6':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.computeSearchOptions -> scoped #7':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.computeSearchOptions -> scoped #8':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsAvailability -> scope #2':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsAvailability -> scope #3':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsAvailability -> scope #4':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsAvailability -> scope #5':
    REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::album -> scope': REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::exif -> scope': REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::materializedShared -> scope': REASON.viewerElsewhere,
  'src/gallery/repositories/smart-facet.repository.ts::mediaType -> scope': REASON.viewerElsewhere,
  // Another member's tag is listed only through a photo that is not private; the owner's own come through their arm.
  'src/repositories/tag.repository.ts::TagRepository.ownedOrSpaceAccessible -> notPrivateWhere': REASON.forOthers,
};

/** A viewer parameter, or an options object that carries one (`PrivateViewerOption(s)`, `{ privateViewer }`). */
const mentionsViewer = (parameter: ts.ParameterDeclaration) =>
  /\bPrivateViewer\w*\b|\bprivateViewer\b/.test(parameter.getText());

const isFunctionLike = (node: ts.Node): node is ts.FunctionLikeDeclaration =>
  ts.isFunctionDeclaration(node) ||
  ts.isMethodDeclaration(node) ||
  ts.isArrowFunction(node) ||
  ts.isFunctionExpression(node);

/** `Class.method`, `function` or the const an arrow is assigned to: stable across edits, unlike line numbers. */
const enclosingName = (node: ts.Node): string => {
  for (let parent = node.parent; parent; parent = parent.parent) {
    if ((ts.isFunctionDeclaration(parent) || ts.isMethodDeclaration(parent)) && parent.name) {
      const owner = ts.findAncestor(parent, ts.isClassDeclaration);
      return (owner?.name ? `${owner.name.getText()}.` : '') + parent.name.getText();
    }
    if (
      ts.isVariableDeclaration(parent) &&
      ts.isIdentifier(parent.name) &&
      parent.initializer &&
      (ts.isArrowFunction(parent.initializer) || ts.isFunctionExpression(parent.initializer))
    ) {
      return parent.name.getText();
    }
  }
  return '<module>';
};

const calleeName = (call: ts.CallExpression) => {
  const callee = call.expression;
  if (ts.isPropertyAccessExpression(callee)) {
    return callee.name.getText();
  }
  return ts.isIdentifier(callee) ? callee.getText() : '?';
};

const leftOut = (argument: ts.Expression | undefined) =>
  !argument || (ts.isIdentifier(argument) && argument.text === 'undefined');

/** On any program: every call that leaves the viewer out, keyed as above. */
export const findCallsWithoutViewer = (program: ts.Program, sources: readonly ts.SourceFile[]): string[] => {
  const checker = program.getTypeChecker();
  // Through `| undefined` (an optional options object) and any union member.
  const carriesViewer = (type: ts.Type): boolean => {
    const present = checker.getNonNullableType(type);
    return present.isUnion()
      ? present.types.some((member) => carriesViewer(member))
      : !!checker.getPropertyOfType(checker.getApparentType(present), 'privateViewer');
  };
  const takesViewer = (parameter: ts.ParameterDeclaration) =>
    mentionsViewer(parameter) || carriesViewer(checker.getTypeAtLocation(parameter));

  // A first pass keeps the checker's signature resolution to the calls that can matter.
  const viewerTaking = new Set<string>();
  for (const source of sources) {
    const visit = (node: ts.Node) => {
      if (isFunctionLike(node) && node.parameters.some((parameter) => takesViewer(parameter))) {
        const name =
          node.name?.getText() ?? (ts.isVariableDeclaration(node.parent) ? node.parent.name.getText() : undefined);
        if (name) {
          viewerTaking.add(name);
        }
      }
      ts.forEachChild(node, visit);
    };
    visit(source);
  }

  /** A parameter given no viewer: left out, or a variable whose type does not carry the options' `privateViewer`. */
  const leavesParameter = (parameter: ts.ParameterDeclaration, argument: ts.Expression | undefined) => {
    const type = checker.getTypeAtLocation(parameter);
    if (!argument || leftOut(argument)) {
      return /\bPrivateViewer\b/.test(checker.typeToString(type)) || carriesViewer(type);
    }
    return (
      !ts.isObjectLiteralExpression(argument) &&
      carriesViewer(type) &&
      !carriesViewer(checker.getTypeAtLocation(argument))
    );
  };

  /** An object literal for a type that carries the viewer, which neither sets it nor spreads anything. */
  const leavesProperty = (argument: ts.Expression) => {
    if (
      !ts.isObjectLiteralExpression(argument) ||
      argument.properties.some(
        (property) => ts.isSpreadAssignment(property) || property.name?.getText() === 'privateViewer',
      )
    ) {
      return false;
    }
    const type = checker.getContextualType(argument);
    return !!type && carriesViewer(type);
  };

  const found: string[] = [];
  for (const source of sources) {
    const file = relative(SERVER_ROOT, source.fileName);
    const visit = (node: ts.Node) => {
      if (ts.isCallExpression(node)) {
        let leaves = node.arguments.some((argument) => leavesProperty(argument));
        if (viewerTaking.has(calleeName(node))) {
          const declaration = checker.getResolvedSignature(node)?.declaration;
          const parameters = declaration && 'parameters' in declaration ? declaration.parameters : [];
          for (const [index, parameter] of parameters.entries()) {
            const spread = node.arguments.slice(0, index + 1).some((argument) => ts.isSpreadElement(argument));
            if (ts.isParameter(parameter) && !spread && leavesParameter(parameter, node.arguments[index])) {
              leaves = true;
            }
          }
        }
        if (leaves) {
          const key = `${file}::${enclosingName(node)} -> ${calleeName(node)}`;
          const ordinal = found.filter((earlier) => earlier.split(' #', 1)[0] === key).length + 1;
          found.push(ordinal === 1 ? key : `${key} #${ordinal}`);
        }
      }
      ts.forEachChild(node, visit);
    };
    visit(source);
  }
  return found.toSorted();
};

describe('private viewer gate', () => {
  it('finds a viewer left out, and lets one passed on through', () => {
    const { program, files } = syntheticProgram({
      [join(SERVER_ROOT, 'src/x.ts')]: [
        'type PrivateViewer = { userId: string };',
        'type Options = { privateViewer?: PrivateViewer; limit?: number };',
        'declare const viewer: PrivateViewer;',
        'declare const options: Options;',
        'declare const bare: { limit?: number };',
        'const read = (privateViewer?: PrivateViewer) => privateViewer;',
        'const search = (query?: Options) => query;',
        'export const passes = () => [read(viewer), search({ privateViewer: viewer }), search(options), search({ ...bare })];',
        'export const omitsViewer = () => read();',
        'export const omitsProperty = () => search({ limit: 1 });',
        'export const omitsObject = () => search();',
        'export const variable = () => search(bare);',
        'export const twice = () => [read(undefined), read()];',
      ].join('\n'),
    });

    expect(findCallsWithoutViewer(program, files)).toEqual([
      'src/x.ts::omitsObject -> search',
      'src/x.ts::omitsProperty -> search',
      'src/x.ts::omitsViewer -> read',
      'src/x.ts::twice -> read',
      'src/x.ts::twice -> read #2',
      'src/x.ts::variable -> search',
    ]);
  });

  it('lists every call that leaves the viewer out, each with its reason', { timeout: 120_000 }, () => {
    const { program, files } = serverProgram();
    const found = findCallsWithoutViewer(program, files);
    const unlisted = found.filter((key) => !(key in ALLOWED));
    const stale = Object.keys(ALLOWED).filter((key) => !found.includes(key));

    // An unlisted call: pass `privateViewer(auth)` (a request) or `PROCESSING` (a job), or, if the strict form is
    // meant, add it above with the reason. A stale entry: the call is gone or now passes a viewer; remove it.
    expect({ unlisted, stale }).toEqual({ unlisted: [], stale: [] });
  });
});
