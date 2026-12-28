import { join } from 'node:path';
import ts from 'typescript';

const SERVER_ROOT = process.cwd();

const isSource = (file: string) =>
  file.startsWith(join(SERVER_ROOT, 'src/')) && !file.endsWith('.spec.ts') && !file.includes('/src/queries/');

/** The server's own sources (no specs, no generated SQL) as one TypeScript program, for the static gates. */
export const serverProgram = () => {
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
  return { program, files: program.getSourceFiles().filter((file) => isSource(file.fileName)) };
};

/** A program of the given files (absolute path -> text), resolving `src/...` imports, for a gate's self-test. */
export const syntheticProgram = (files: Record<string, string>) => {
  const host = ts.createCompilerHost({ baseUrl: SERVER_ROOT, paths: { 'src/*': ['src/*'] } });
  const read = host.readFile;
  host.readFile = (name) => files[name] ?? read(name);
  host.fileExists = (name) => name in files || ts.sys.fileExists(name);
  const getSource = host.getSourceFile;
  host.getSourceFile = (name, version) =>
    name in files ? ts.createSourceFile(name, files[name], version, true) : getSource(name, version);
  const program = ts.createProgram({
    rootNames: Object.keys(files),
    options: { baseUrl: SERVER_ROOT, paths: { 'src/*': ['src/*'] }, noEmit: true },
    host,
  });
  return { program, files: program.getSourceFiles().filter((file) => file.fileName in files) };
};
