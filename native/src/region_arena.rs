//! Region-pooled vertex arena allocator for reducing per-section GPU buffers and draw calls.
//!
//! Instead of allocating one GPU buffer per section (hundreds of tiny buffers and bindings per
//! frame), sections are sub-allocated inside larger region arenas aligned to vertex stride.
//! Freed ranges are coalesced in-place so terrain updates reuse existing GPU memory without
//! churning driver allocations on integrated GPUs.

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ArenaSlice {
    pub offset_bytes: u32,
    pub size_bytes: u32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct FreeBlock {
    offset: u32,
    size: u32,
}

pub struct RegionArena {
    capacity: u32,
    alignment: u32,
    free: Vec<FreeBlock>,
    used_bytes: u32,
}

impl RegionArena {
    pub fn new(capacity_bytes: u32, alignment_bytes: u32) -> Self {
        let alignment = alignment_bytes.max(1);
        let aligned_capacity = (capacity_bytes / alignment) * alignment;
        Self {
            capacity: aligned_capacity,
            alignment,
            free: if aligned_capacity > 0 {
                vec![FreeBlock {
                    offset: 0,
                    size: aligned_capacity,
                }]
            } else {
                Vec::new()
            },
            used_bytes: 0,
        }
    }

    pub fn capacity_bytes(&self) -> u32 {
        self.capacity
    }

    pub fn used_bytes(&self) -> u32 {
        self.used_bytes
    }

    pub fn free_bytes(&self) -> u32 {
        self.capacity.saturating_sub(self.used_bytes)
    }

    pub fn alloc(&mut self, size_bytes: u32) -> Option<ArenaSlice> {
        if size_bytes == 0 {
            return None;
        }
        let aligned = self.align_up(size_bytes)?;
        // First-fit scan keeps fragmentation low and executes in nanoseconds for typical counts.
        let idx = self.free.iter().position(|b| b.size >= aligned)?;
        let block = self.free[idx];
        if block.size == aligned {
            self.free.remove(idx);
        } else {
            self.free[idx] = FreeBlock {
                offset: block.offset + aligned,
                size: block.size - aligned,
            };
        }
        self.used_bytes += aligned;
        Some(ArenaSlice {
            offset_bytes: block.offset,
            size_bytes: aligned,
        })
    }

    pub fn free(&mut self, slice: ArenaSlice) {
        if slice.size_bytes == 0 {
            return;
        }
        let start = slice.offset_bytes;
        let end = start.saturating_add(slice.size_bytes);
        if end > self.capacity {
            return;
        }
        self.used_bytes = self.used_bytes.saturating_sub(slice.size_bytes);

        let pos = self
            .free
            .binary_search_by_key(&start, |b| b.offset)
            .unwrap_or_else(|p| p);
        self.free.insert(
            pos,
            FreeBlock {
                offset: start,
                size: slice.size_bytes,
            },
        );

        // Coalesce with right neighbor if contiguous.
        if pos + 1 < self.free.len() {
            let cur = self.free[pos];
            let next = self.free[pos + 1];
            if cur.offset + cur.size == next.offset {
                self.free[pos].size += next.size;
                self.free.remove(pos + 1);
            }
        }
        // Coalesce with left neighbor if contiguous.
        if pos > 0 {
            let prev = self.free[pos - 1];
            let cur = self.free[pos];
            if prev.offset + prev.size == cur.offset {
                self.free[pos - 1].size += cur.size;
                self.free.remove(pos);
            }
        }
    }

    pub fn reset(&mut self) {
        self.free.clear();
        if self.capacity > 0 {
            self.free.push(FreeBlock {
                offset: 0,
                size: self.capacity,
            });
        }
        self.used_bytes = 0;
    }

    fn align_up(&self, value: u32) -> Option<u32> {
        let rem = value % self.alignment;
        if rem == 0 {
            Some(value)
        } else {
            value.checked_add(self.alignment - rem)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn allocates_aligned_and_coalesces_on_free() {
        let mut arena = RegionArena::new(1024, 32);
        let a = arena.alloc(100).unwrap();
        let b = arena.alloc(200).unwrap();
        assert_eq!(a.offset_bytes, 0);
        assert_eq!(a.size_bytes, 128);
        assert_eq!(b.offset_bytes, 128);
        assert_eq!(b.size_bytes, 224);
        assert_eq!(arena.used_bytes(), 352);

        arena.free(a);
        arena.free(b);
        assert_eq!(arena.used_bytes(), 0);
        assert_eq!(arena.free.len(), 1);
        assert_eq!(arena.free[0].offset, 0);
        assert_eq!(arena.free[0].size, 1024);
    }
}
