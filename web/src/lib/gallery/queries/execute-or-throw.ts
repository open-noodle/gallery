import { executeMutation } from '#lib/queries/client.ts';
import type { CreateMutationOptions } from '@tanstack/svelte-query';

type Execute<TData, TError, TVariables, TOnMutateResult> = (
  options: () => CreateMutationOptions<TData, TError, TVariables, TOnMutateResult>,
  variables: TVariables,
  mutateOptions: { onError: (error: TError) => void },
) => Promise<TData | undefined>;

/**
Run a mutation without its error toast and rethrow its failure, for a caller that reports failures
itself. executeMutation handles errors through toasts and resolves undefined, which would read like a
success.
*/
export async function executeOrThrow<TData, TError, TVariables, TOnMutateResult>(
  options: () => CreateMutationOptions<TData, TError, TVariables, TOnMutateResult>,
  variables: TVariables,
): Promise<TData> {
  let failure: { error: TError } | undefined;
  const execute = executeMutation as unknown as Execute<TData, TError, TVariables, TOnMutateResult>;
  const data = await execute(() => ({ ...options(), meta: { error: { toast: false } } }), variables, {
    onError: (error) => {
      failure = { error };
    },
  });
  if (failure) {
    throw failure.error;
  }
  return data as TData;
}
