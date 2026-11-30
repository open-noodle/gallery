import { goto } from '$app/navigation';

export const clearQueryParam = async (queryParam: string, url: URL) => {
  if (!url.searchParams.has(queryParam)) {
    return;
  }

  url.searchParams.delete(queryParam);
  await goto(url, { reset: false });
};
