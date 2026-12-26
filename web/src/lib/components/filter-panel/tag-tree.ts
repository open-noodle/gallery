import type { TagOption } from './filter-panel';

/**
The filter panel's tag list as a tree (#891, specs/2026-12-26-parent-tags-in-filters-design.md). The server lists each
tag by its full path (`Travel/Europe/Greece`) and, since #891, every level above a listed tag too, so the levels are
built from the paths alone. A tag goes under the nearest level above it that the list names, and shows the rest of its
path; a list that names no levels (an answer from before #891) is a flat list of full paths, as it always was.
*/
export interface TagTreeNode {
  /** The full path, unique in the tree. */
  path: string;
  /** The path below the parent node, usually the last level: what the row shows. */
  name: string;
  /**
  The tags with this path. Usually one; tag names are unique per user only, so a space's photos can carry two users'
  tags with one name, and each keeps its own row, as in the flat list.
  */
  ids: string[];
  depth: number;
  children: TagTreeNode[];
  /** Tags below this level, at every depth: the "N inside" of a closed row. */
  inside: number;
}

/** One rendered row: one tag of a node. */
export interface TagTreeRow {
  key: string;
  node: TagTreeNode;
  id: string;
  /** The node's first row carries its chevron. */
  first: boolean;
}

export const tagLevelName = (path: string) => path.slice(path.lastIndexOf('/') + 1);

export const tagParentPath = (path: string) => {
  const end = path.lastIndexOf('/');
  return end === -1 ? '' : path.slice(0, end);
};

/** Builds the tree in the order the tags arrive: the server sorts by path, so siblings come sorted. */
export function buildTagTree(tags: TagOption[]): TagTreeNode[] {
  const byPath = new Map<string, TagTreeNode>();
  for (const tag of tags) {
    const node = byPath.get(tag.name);
    if (node) {
      node.ids.push(tag.id);
    } else {
      byPath.set(tag.name, { path: tag.name, name: tag.name, ids: [tag.id], depth: 0, children: [], inside: 0 });
    }
  }

  const roots: TagTreeNode[] = [];
  for (const node of byPath.values()) {
    let parentPath = tagParentPath(node.path);
    while (parentPath && !byPath.has(parentPath)) {
      parentPath = tagParentPath(parentPath);
    }
    const parent = parentPath ? byPath.get(parentPath) : undefined;
    if (parent) {
      node.name = node.path.slice(parentPath.length + 1);
      parent.children.push(node);
    } else {
      roots.push(node);
    }
  }

  const settle = (node: TagTreeNode, depth: number): number => {
    node.depth = depth;
    node.inside = node.children.reduce((sum, child) => sum + child.ids.length + settle(child, depth + 1), 0);
    return node.inside;
  };
  for (const root of roots) {
    settle(root, 0);
  }

  return roots;
}

/** Whether any tag has a level above it, so the list needs chevrons at all. */
export const hasLevels = (roots: TagTreeNode[]) => roots.some((root) => root.children.length > 0);

/** The rows a reader sees: every node of every open branch, depth first. */
export function visibleTagRows(roots: TagTreeNode[], isOpen: (node: TagTreeNode) => boolean): TagTreeRow[] {
  const rows: TagTreeRow[] = [];
  const visit = (node: TagTreeNode) => {
    for (const [index, id] of node.ids.entries()) {
      rows.push({ key: id, node, id, first: index === 0 });
    }
    if (node.children.length > 0 && isOpen(node)) {
      for (const child of node.children) {
        visit(child);
      }
    }
  };
  for (const root of roots) {
    visit(root);
  }
  return rows;
}

/** The paths above each given tag, so a branch holding a selected tag opens by itself. */
export function pathsAbove(tags: TagOption[], ids: string[]): Set<string> {
  const paths = new Set<string>();
  for (const tag of tags) {
    if (!ids.includes(tag.id)) {
      continue;
    }
    for (let path = tagParentPath(tag.name); path; path = tagParentPath(path)) {
      paths.add(path);
    }
  }
  return paths;
}
