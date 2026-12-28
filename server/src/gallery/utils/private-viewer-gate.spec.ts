// Static guard for private mode (specs/2026-12-27-private-mode-design.md, "Who may see or act on a private photo").
// A read that takes a viewer and is given none applies the strict form: no private photo, for anyone. That is right
// where the result goes to everyone or to other people, and wrong where the caller is processing (a job, which passes
// `PROCESSING`) or answering a request (which passes `privateViewer(auth)`): there it hides the owner's photos from
// the job or from the unlocked owner, silently. Nothing in the types tells the two apart, so this gate lists every
// call in server/src that leaves the viewer out, each with its reason. A new one fails until it is either given the
// viewer it means or added here with a reason.
//
// What counts as leaving it out: a parameter typed with `PrivateViewer` given no argument (or `undefined`), and an
// object literal whose type has a `privateViewer` property it does not set (spreads count as passing it on). It reads
// the program with the TypeScript checker, so a call is matched to the declaration it really resolves to.
import { join, relative } from 'node:path';
import ts from 'typescript';
import { describe, expect, it } from 'vitest';

const SERVER_ROOT = process.cwd();

/** The reasons, each meaning one case of the spec's table. */
const REASON = {
  forEveryone:
    'case 3: the result is shown to everyone (a stored cover or face, a shared value on a Space or album), so it never holds a private photo',
  forOthers:
    'case 3: the result goes only to people who are not the owner (other users’ phones, link visitors, push recipients)',
  findsPrivate: "private mode's own bookkeeping: the negated check selects the private photos themselves",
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
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.countPrivateInAlbum -> notPrivateFor':
    REASON.findsPrivate,
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.countPrivate -> notPrivateFor':
    REASON.findsPrivate,
  'src/gallery/repositories/private-mode.repository.ts::countedPrivate -> notPrivateFor': REASON.findsPrivate,
  'src/gallery/utils/access-private.ts::unhiddenAssetIds -> getDeniedIds': REASON.forEveryone,
  'src/gallery/utils/album-private.ts::albumCoverForEveryone -> getCoverStandIns': REASON.forEveryone,
  'src/gallery/utils/album-private.ts::withoutPrivateLinkAssets -> getDeniedIds': REASON.forOthers,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.bulkAddUserAssets -> notPrivateWhere':
    REASON.forEveryone,
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.deleteSpacePeopleSeenOnlyOn -> spacePersonNotOnlyPrivate':
    REASON.phoneStreams,
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.getOwnersWithPrivatePhotos -> notPrivateFor':
    REASON.findsPrivate,
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.getPrivateIds -> notPrivateFor':
    REASON.findsPrivate,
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
  'src/gallery/repositories/space-people-sync.repository.ts::SharedSpacePersonFaceSync.getBackfill -> notPrivateWhere':
    REASON.phoneStreams,
  'src/gallery/repositories/space-people-sync.repository.ts::SharedSpacePersonFaceSync.getUpserts -> notPrivateWhere':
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
  'src/gallery/utils/person-private.ts::spacePersonSyncFaceId -> spacePersonFaceIdFor': REASON.phoneStreams,
  'src/gallery/utils/private-outbound.ts::isPrivateForOthers -> getDeniedIds': REASON.forOthers,
  'src/gallery/utils/private-sync.ts::privateOwnerSyncAsset -> stackFolded': REASON.phoneStacks,
  'src/gallery/utils/private-sync.ts::spaceSyncGate -> notPrivateFor': REASON.forOthers,
  'src/gallery/utils/private-sync.ts::syncNotPrivate -> notPrivateFor': REASON.forOthers,
  'src/gallery/utils/private-sync.ts::syncNotPrivateUnlessOwn -> notPrivateFor': REASON.forOthers,
  'src/gallery/utils/stack-stand-in.ts::isShownStackPrimary -> shownStackPrimary': REASON.phoneStacks,
  'src/gallery/utils/stack-stand-in.ts::isShownStackPrimary -> stackFolded': REASON.phoneStacks,
  'src/gallery/utils/stack-stand-in.ts::syncAssetStackId -> stackFolded': REASON.phoneStacks,
  'src/gallery/utils/stack-stand-in.ts::syncStackColumns -> shownStackPrimary': REASON.phoneStacks,
  'src/gallery/utils/stack-stand-in.ts::syncStackShown -> stackFolded': REASON.phoneStacks,
  'src/repositories/asset.repository.ts::AssetRepository.update -> getById': REASON.stackMembersUnread,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLastAssetAddedAt -> notPrivateWhere':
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
  'src/services/shared-space.service.ts::SharedSpaceService.deleteSpacePerson -> isSpacePersonHiddenFor':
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
  // Another member's tag is listed only through a photo that is not private; the owner's own come through their arm.
  'src/repositories/tag.repository.ts::TagRepository.ownedOrSpaceAccessible -> notPrivateWhere': REASON.forOthers,
};

const isSource = (file: string) =>
  file.startsWith(join(SERVER_ROOT, 'src/')) && !file.endsWith('.spec.ts') && !file.includes('/src/queries/');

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

const findCallsWithoutViewer = (): string[] => {
  const config = ts.getParsedCommandLineOfConfigFile(
    join(SERVER_ROOT, 'tsconfig.json'),
    {},
    { ...ts.sys, onUnRecoverableConfigFileDiagnostic: () => {} },
  );
  if (!config) {
    throw new Error('tsconfig.json not readable');
  }
  const program = ts.createProgram({
    rootNames: config.fileNames.filter((file) => isSource(file)),
    options: config.options,
  });
  const checker = program.getTypeChecker();
  // Through `| undefined` (an optional options object) and any union member.
  const carriesViewer = (type: ts.Type): boolean => {
    const present = checker.getNonNullableType(type);
    return present.isUnion()
      ? present.types.some((member) => carriesViewer(member))
      : !!checker.getPropertyOfType(checker.getApparentType(present), 'privateViewer');
  };
  const sources = program.getSourceFiles().filter((file) => isSource(file.fileName));

  // A syntactic first pass keeps the checker to the calls that can matter.
  const viewerTaking = new Set<string>();
  for (const source of sources) {
    const visit = (node: ts.Node) => {
      if (isFunctionLike(node) && node.parameters.some((parameter) => mentionsViewer(parameter))) {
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

  const found = new Set<string>();
  for (const source of sources) {
    const file = relative(SERVER_ROOT, source.fileName);
    const visit = (node: ts.Node) => {
      if (ts.isCallExpression(node)) {
        const key = `${file}::${enclosingName(node)} -> ${calleeName(node)}`;
        if (viewerTaking.has(calleeName(node))) {
          const declaration = checker.getResolvedSignature(node)?.declaration;
          const parameters = declaration && 'parameters' in declaration ? declaration.parameters : [];
          for (const [index, parameter] of parameters.entries()) {
            const spread = node.arguments.slice(0, index + 1).some((argument) => ts.isSpreadElement(argument));
            if (!ts.isParameter(parameter) || !mentionsViewer(parameter) || spread || !leftOut(node.arguments[index])) {
              continue;
            }
            const type = checker.getTypeAtLocation(parameter);
            if (/\bPrivateViewer\b/.test(checker.typeToString(type)) || carriesViewer(type)) {
              found.add(key);
            }
          }
        }
        for (const argument of node.arguments) {
          const passesIt =
            !ts.isObjectLiteralExpression(argument) ||
            argument.properties.some(
              (property) => ts.isSpreadAssignment(property) || property.name?.getText() === 'privateViewer',
            );
          if (passesIt) {
            continue;
          }
          const type = checker.getContextualType(argument);
          if (type && carriesViewer(type)) {
            found.add(key);
          }
        }
      }
      ts.forEachChild(node, visit);
    };
    visit(source);
  }
  return [...found].toSorted();
};

describe('private viewer gate', () => {
  it('lists every call that leaves the viewer out, each with its reason', { timeout: 120_000 }, () => {
    const found = findCallsWithoutViewer();
    const unlisted = found.filter((key) => !(key in ALLOWED));
    const stale = Object.keys(ALLOWED).filter((key) => !found.includes(key));

    // An unlisted call: pass `privateViewer(auth)` (a request) or `PROCESSING` (a job), or, if the strict form is
    // meant, add it above with the reason. A stale entry: the call is gone or now passes a viewer; remove it.
    expect({ unlisted, stale }).toEqual({ unlisted: [], stale: [] });
  });
});
