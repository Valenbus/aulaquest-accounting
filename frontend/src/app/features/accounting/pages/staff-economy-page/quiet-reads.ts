import {
  computed,
  effect,
  linkedSignal,
  signal,
  untracked,
  type Resource,
  type Signal,
} from '@angular/core';

import { valueOr, type ReloadableResource } from '../../../../core/http';

/** A resource a quiet read reloads, and follows until it settles. */
export type QuietResource = ReloadableResource & {
  isLoading(): boolean;
  error(): unknown;
};

/** The reads a page makes by itself, and whether the last of them failed. */
export interface QuietReads {
  /**
   * True while a read the page made by itself is out, or after it failed: the list keeps what it
   * shows, with no spinner, no `aria-busy`, no `inert` and no error state.
   */
  readonly hidden: Signal<boolean>;
  /** Starts the reads of `reload` as quiet ones. */
  run(reload: () => void): void;
}

/**
 * Reads a page makes by itself, on a push of the back (`ResourceInvalidationService`): nobody asked
 * for them, so they must not mark the list busy (a screen reader would announce it each time, the
 * table would go inert under the pointer and the focus would be lost), and when one fails the list
 * keeps what it showed instead of the error. The next read the person asks for (another page, a
 * filter, a retry) clears a quiet failure, and shows its own spinner and error as usual.
 * `cohort-grades-page` does the same for the gradebook. Call it in an injection context.
 *
 * @param resources the resources the quiet reads reload
 */
export function quietReads(resources: () => readonly QuietResource[]): QuietReads {
  const active = signal(false);
  const failed = signal(false);
  const loading = (): boolean => resources().some(resource => resource.isLoading());

  // Follows each read: one the person asks for clears a quiet failure, and once a quiet read ends
  // the mark goes, remembering whether it failed. Both writes happen together, so `hidden` never
  // lets an error through between them.
  effect(() => {
    const busy = loading();
    const error = resources().some(resource => !!resource.error());
    untracked(() => {
      if (busy) {
        if (!active()) failed.set(false);
        return;
      }
      failed.set(error && active());
      active.set(false);
    });
  });

  return {
    hidden: computed(() => active() || failed()),
    run: (reload: () => void): void => {
      active.set(true);
      reload();
      // Nothing to read (no course yet, a closed panel): the mark must not wait for a read that
      // never comes, or it would hide the next one the person asks for.
      if (!untracked(loading)) active.set(false);
    },
  };
}

/**
 * The value of a resource that a quiet failure does not take away: while `quiet` hides one, the
 * last value read stays; any other failure empties it, as `valueOr` does.
 *
 * @param resource the resource to read
 * @param quiet the quiet reads that may reload it; a function, as it may be declared after
 */
export function heldValue<T>(
  resource: Resource<T>,
  quiet: () => QuietReads,
): Signal<T | undefined> {
  return linkedSignal<{ value: T | undefined; hold: boolean }, T | undefined>({
    source: () => ({ value: valueOr(resource, undefined), hold: quiet().hidden() }),
    computation: ({ value, hold }, previous) => value ?? (hold ? previous?.value : undefined),
  });
}
