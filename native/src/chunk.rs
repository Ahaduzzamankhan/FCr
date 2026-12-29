
#[derive(Clone, Copy, Debug, Hash, PartialEq, Eq)]
pub struct SectionKey {
    pub x: i32,
    pub y: i32,
    pub z: i32,
}

impl SectionKey {
    pub fn new(x: i32, y: i32, z: i32) -> Self {
        SectionKey { x, y, z }
    }
}
