use super::v2_density::{DensityProgramV2, SplineNode};

#[derive(Clone, Copy, Debug)]
pub struct DensityBounds {
    pub min: f64,
    pub max: f64,
}

impl DensityBounds {
    pub const UNKNOWN: Self = Self {
        min: f64::NEG_INFINITY,
        max: f64::INFINITY,
    };

    pub fn point(value: f64) -> Self {
        Self {
            min: value,
            max: value,
        }
    }

    pub fn hull(self, other: Self) -> Self {
        Self {
            min: self.min.min(other.min),
            max: self.max.max(other.max),
        }
    }

    pub fn add(self, other: Self) -> Self {
        Self {
            min: self.min + other.min,
            max: self.max + other.max,
        }
    }

    pub fn neg(self) -> Self {
        Self {
            min: -self.max,
            max: -self.min,
        }
    }

    pub fn sub(self, other: Self) -> Self {
        self.add(other.neg())
    }

    pub fn mul(self, other: Self) -> Self {
        let values = [
            self.min * other.min,
            self.min * other.max,
            self.max * other.min,
            self.max * other.max,
        ];
        if values.iter().any(|v| v.is_nan()) {
            return Self::UNKNOWN;
        }
        Self {
            min: values.into_iter().fold(f64::INFINITY, f64::min),
            max: values.into_iter().fold(f64::NEG_INFINITY, f64::max),
        }
    }

    fn reciprocal(self) -> Self {
        if self.min <= 0.0 && self.max >= 0.0 {
            return Self::UNKNOWN;
        }
        let a = 1.0 / self.min;
        let b = 1.0 / self.max;
        Self {
            min: a.min(b),
            max: a.max(b),
        }
    }

    pub fn clamp(self, min: f64, max: f64) -> Self {
        Self {
            min: self.min.clamp(min, max),
            max: self.max.clamp(min, max),
        }
    }

    pub fn contains(self, v: f64) -> bool {
        self.min <= v && v <= self.max
    }
}

pub trait IntervalBounds {
    fn bounds_y(&self, root: usize, x: i32, min_y: i32, max_y: i32, z: i32) -> DensityBounds;
    fn bounds_y_cached(
        &self,
        root: usize,
        x: i32,
        min_y: i32,
        max_y: i32,
        z: i32,
        nodes: &mut Vec<Option<DensityBounds>>,
        splines: &mut Vec<Option<DensityBounds>>,
    ) -> DensityBounds;
    fn is_pointwise(&self, root: usize) -> bool;
}

impl IntervalBounds for DensityProgramV2 {
    fn bounds_y(&self, root: usize, x: i32, min_y: i32, max_y: i32, z: i32) -> DensityBounds {
        let mut nodes = Vec::new();
        let mut splines = Vec::new();
        self.bounds_y_cached(root, x, min_y, max_y, z, &mut nodes, &mut splines)
    }

    fn bounds_y_cached(
        &self,
        root: usize,
        x: i32,
        min_y: i32,
        max_y: i32,
        z: i32,
        nodes: &mut Vec<Option<DensityBounds>>,
        splines: &mut Vec<Option<DensityBounds>>,
    ) -> DensityBounds {
        nodes.clear();
        nodes.resize(self.nodes.len(), None);
        splines.clear();
        splines.resize(self.splines.len(), None);
        let mut bounds = self.node_bounds(root, x, min_y, max_y, z, nodes, splines);
        if bounds.min.is_finite() && bounds.max.is_finite() {
            let padding = (bounds.min.abs().max(bounds.max.abs()) * 1.0e-6) + 1.0e-6;
            bounds.min -= padding;
            bounds.max += padding;
        }
        bounds
    }

    fn is_pointwise(&self, root: usize) -> bool {
        thread_local! {
            static PW_SCRATCH: std::cell::RefCell<(Vec<bool>, Vec<bool>)> =
                const { std::cell::RefCell::new((Vec::new(), Vec::new())) };
        }
        PW_SCRATCH.with(|cell| {
            let (nodes, splines) = &mut *cell.borrow_mut();
            nodes.clear();
            nodes.resize(self.nodes.len(), false);
            splines.clear();
            splines.resize(self.splines.len(), false);
            self.pointwise_node(root, nodes, splines)
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::worldgen::v2_density::{Node, OP_BINARY, OP_CLAMP, OP_GRADIENT_FN, OP_SPLINE};

    fn node(op: u8, args: [f64; 8]) -> Node {
        Node { op, a: args }
    }

    #[test]
    fn propagated_bounds_contain_sampled_density_values() {
        let mut constant = [0.0; 8];
        constant[0] = 3.0;
        let mut gradient = [0.0; 8];
        gradient[0] = 1.0;
        gradient[1] = 0.0;
        gradient[2] = -64.0;
        gradient[3] = 320.0;
        gradient[4] = 0.0;
        gradient[5] = 1.0;
        let mut add = [0.0; 8];
        add[0] = 0.0;
        add[1] = 0.0;
        add[2] = 1.0;
        let mut clamp = [0.0; 8];
        clamp[0] = 2.0;
        clamp[1] = -2.0;
        clamp[2] = 2.0;
        let mut spline = [0.0; 8];
        spline[0] = 2.0;
        let program = DensityProgramV2 {
            nodes: vec![
                node(0, constant),
                node(OP_GRADIENT_FN, gradient),
                node(OP_BINARY, add),
                node(OP_CLAMP, clamp),
                node(OP_SPLINE, spline),
            ],
            splines: vec![
                SplineNode::Constant(0.5),
                SplineNode::Constant(-0.5),
                SplineNode::Multipoint {
                    coordinate: 1,
                    locations: vec![0.0, 1.0],
                    derivatives: vec![0.25, -0.25],
                    values: vec![0, 1],
                },
            ],
            ..DensityProgramV2::default()
        };
        for root in 0..program.nodes.len() {
            let bounds = program.bounds_y(root, 0, -80, 240, 0);
            for y in -80..=240 {
                let value = program.eval_point(root, 0, y, 0) as f64;
                assert!(
                    bounds.min <= value && value <= bounds.max,
                    "root={root} y={y} bounds={bounds:?} value={value}"
                );
            }
        }
    }

    #[test]
    fn pruning_is_refused_for_non_pointwise_nodes() {
        let mut constant = [0.0; 8];
        constant[0] = 1.0;
        let mut find_top = [0.0; 8];
        find_top[0] = 0.0;
        find_top[1] = 0.0;
        find_top[2] = -64.0;
        find_top[3] = 8.0;
        let program = DensityProgramV2 {
            nodes: vec![node(0, constant), node(20, find_top)],
            ..DensityProgramV2::default()
        };
        assert!(program.is_pointwise(0));
        assert!(!program.is_pointwise(1));
    }
}

impl DensityProgramV2 {
    fn noise_bound(&self, stack: usize) -> f64 {
        self.noises
            .get(stack)
            .map(|s| {
                s.layers
                    .iter()
                    .map(|l| l.amp.abs() as f64 * if l.noise.fudge.is_some() { 4.0 } else { 2.0 })
                    .sum()
            })
            .unwrap_or(f64::INFINITY)
    }

    fn node_bounds(
        &self,
        idx: usize,
        x: i32,
        min_y: i32,
        max_y: i32,
        z: i32,
        cache: &mut [Option<DensityBounds>],
        spline_cache: &mut [Option<DensityBounds>],
    ) -> DensityBounds {
        if idx >= self.nodes.len() {
            return DensityBounds::UNKNOWN;
        }
        if let Some(v) = cache[idx] {
            return v;
        }
        let n = self.nodes[idx];
        let mut child =
            |index: usize| self.node_bounds(index, x, min_y, max_y, z, cache, spline_cache);
        let result = match n.op {
            0 => DensityBounds::point(n.a[0]),
            1 | 16 => {
                let axis = n.a[0] as u8;
                let tiling = n.a[1] as u8;
                let from = n.a[2];
                let to = n.a[3];
                let from_v = n.a[4];
                let to_v = n.a[5];
                let (lo, hi) = match axis {
                    0 => (x as f64, x as f64),
                    1 => (min_y as f64, max_y as f64),
                    _ => (z as f64, z as f64),
                };
                if axis == 1 && tiling == 0 && from != to {
                    let f = |y: f64| {
                        let q = y.clamp(from.min(to), from.max(to));
                        from_v + (q - from) * ((to_v - from_v) / (to - from))
                    };
                    let a = f(lo);
                    let b = f(hi);
                    DensityBounds {
                        min: a.min(b),
                        max: a.max(b),
                    }
                } else {
                    DensityBounds {
                        min: from_v.min(to_v),
                        max: from_v.max(to_v),
                    }
                }
            }
            2 => {
                let v = child(n.a[1] as usize);
                match n.a[0] as u8 {
                    0 => DensityBounds {
                        min: if v.contains(0.0) {
                            0.0
                        } else {
                            v.min.abs().min(v.max.abs())
                        },
                        max: v.min.abs().max(v.max.abs()),
                    },
                    1 => DensityBounds {
                        min: if v.contains(0.0) {
                            0.0
                        } else {
                            v.min.abs().min(v.max.abs()).powi(2)
                        },
                        max: v.min.abs().max(v.max.abs()).powi(2),
                    },
                    2 => {
                        let a = v.min.powi(3);
                        let b = v.max.powi(3);
                        DensityBounds {
                            min: a.min(b),
                            max: a.max(b),
                        }
                    }
                    3 | 4 => {
                        let scale = if n.a[0] as u8 == 3 { 0.5 } else { 0.25 };
                        let f = |q: f64| if q > 0.0 { q } else { q * scale };
                        DensityBounds {
                            min: f(v.min).min(f(v.max)),
                            max: f(v.min).max(f(v.max)),
                        }
                    }
                    5 => {
                        let f = |q: f64| {
                            let c = q.clamp(-1.0, 1.0);
                            c / 2.0 - c * c * c / 24.0
                        };
                        DensityBounds {
                            min: f(v.min).min(f(v.max)),
                            max: f(v.min).max(f(v.max)),
                        }
                    }
                    6 => v.reciprocal(),
                    7 if v.min >= 0.0 => DensityBounds {
                        min: v.min.sqrt(),
                        max: v.max.sqrt(),
                    },
                    8 => v.neg(),
                    10 => {
                        let lo: f64 = if v.min < 0.0 {
                            -1.0
                        } else if v.min > 0.0 {
                            1.0
                        } else {
                            0.0
                        };
                        let hi: f64 = if v.max < 0.0 {
                            -1.0
                        } else if v.max > 0.0 {
                            1.0
                        } else {
                            0.0
                        };
                        DensityBounds {
                            min: lo.min(hi),
                            max: lo.max(hi),
                        }
                    }
                    _ => DensityBounds::UNKNOWN,
                }
            }
            3 => {
                let a = child(n.a[1] as usize);
                let b = child(n.a[2] as usize);
                match n.a[0] as u8 {
                    0 => a.add(b),
                    1 => a.mul(b),
                    2 => DensityBounds {
                        min: a.min.min(b.min),
                        max: a.max.min(b.max),
                    },
                    3 => DensityBounds {
                        min: a.min.max(b.min),
                        max: a.max.max(b.max),
                    },
                    4 => a.sub(b),
                    5 => a.mul(b.reciprocal()),
                    _ => DensityBounds::UNKNOWN,
                }
            }
            4 => child(n.a[0] as usize).clamp(n.a[1], n.a[2]),
            5 => {
                let alpha = child(n.a[0] as usize);
                let a = child(n.a[1] as usize);
                let b = child(n.a[2] as usize);
                if alpha.min >= 0.0 && alpha.max <= 1.0 {
                    a.hull(b)
                } else {
                    a.mul(DensityBounds::point(1.0).sub(alpha))
                        .add(b.mul(alpha))
                }
            }
            6 => {
                let dx = (n.a[0] - x as f64).abs();
                let dz = (n.a[2] - z as f64).abs();
                let py = n.a[1];
                let dy_min = if py >= min_y as f64 && py <= max_y as f64 {
                    0.0
                } else {
                    (py - min_y as f64).abs().min((py - max_y as f64).abs())
                };
                let dy_max = (py - min_y as f64).abs().max((py - max_y as f64).abs());
                match n.a[3] as u8 {
                    0 => DensityBounds {
                        min: (dx * dx + dy_min * dy_min + dz * dz).sqrt(),
                        max: (dx * dx + dy_max * dy_max + dz * dz).sqrt(),
                    },
                    1 => DensityBounds {
                        min: dx * dx + dy_min * dy_min + dz * dz,
                        max: dx * dx + dy_max * dy_max + dz * dz,
                    },
                    2 => DensityBounds {
                        min: dx + dy_min + dz,
                        max: dx + dy_max + dz,
                    },
                    _ => DensityBounds {
                        min: dx.max(dy_min).max(dz),
                        max: dx.max(dy_max).max(dz),
                    },
                }
            }
            7 | 15 => {
                let amp = if n.op == 7 {
                    n.a[3].abs()
                } else {
                    n.a[2].abs()
                };
                let b = self.noise_bound(n.a[0] as usize) * amp;
                DensityBounds { min: -b, max: b }
            }
            8 => {
                let b = self.noise_bound(n.a[0] as usize) * n.a[6].abs();
                DensityBounds { min: -b, max: b }
            }
            9 => {
                let input = child(n.a[0] as usize);
                let mut out = None;
                if input.min < n.a[1] || input.max >= n.a[2] {
                    out = Some(child(n.a[4] as usize));
                }
                if input.max >= n.a[1] && input.min < n.a[2] {
                    let v = child(n.a[3] as usize);
                    out = Some(out.map(|q: DensityBounds| q.hull(v)).unwrap_or(v));
                }
                out.unwrap_or(DensityBounds::UNKNOWN)
            }
            10 => {
                let base = child(n.a[0] as usize);
                let exp = if n.a[2] >= 0.0 {
                    child(n.a[2] as usize)
                } else {
                    DensityBounds::point(n.a[1])
                };
                if exp.min == exp.max && exp.min >= 0.0 && exp.min <= 8.0 && exp.min.fract() == 0.0
                {
                    let e = exp.min as i32;
                    let a = base.min.powi(e);
                    let b = base.max.powi(e);
                    DensityBounds {
                        min: if e % 2 == 0 && base.contains(0.0) {
                            0.0
                        } else {
                            a.min(b)
                        },
                        max: a.max(b),
                    }
                } else {
                    DensityBounds::UNKNOWN
                }
            }
            11 => DensityBounds::UNKNOWN,
            12 => {
                let axis = n.a[0] as u8;
                let c = n.a[1] as i32;
                match axis {
                    1 => self.node_bounds(n.a[2] as usize, x, c, c, z, cache, spline_cache),
                    0 => self.node_bounds(n.a[2] as usize, c, c, c, z, cache, spline_cache),
                    _ => self.node_bounds(n.a[2] as usize, x, c, c, c, cache, spline_cache),
                }
            }
            13 => {
                let v = child(n.a[0] as usize);
                DensityBounds {
                    min: v.min.min(0.0),
                    max: v.max.max(1.0),
                }
            }
            14 => DensityBounds {
                min: -1.0,
                max: 1.0,
            },
            17 => self.spline_bounds(n.a[0] as usize, x, min_y, max_y, z, cache, spline_cache),
            18 => {
                let a = self.noise_bound(n.a[0] as usize);
                let b = self.noise_bound(n.a[1] as usize);
                DensityBounds {
                    min: -a.max(b),
                    max: a.max(b),
                }
            }
            19 => {
                let c = (n.a[4] as i32).max(1);
                self.node_bounds(
                    n.a[0] as usize,
                    x,
                    min_y - c,
                    max_y + c,
                    z,
                    cache,
                    spline_cache,
                )
            }
            20 => {
                let upper = child(n.a[1] as usize);
                DensityBounds {
                    min: n.a[2],
                    max: n.a[2].max(upper.max),
                }
            }
            22 => DensityBounds::point(if n.a[0] as u8 == 0 { 1.0 } else { 0.0 }),
            23 => {
                let b =
                    self.noise_bound(n.a[1] as usize) * if n.a[2] as u8 == 0 { 2.0 } else { 3.0 };
                DensityBounds { min: 0.0, max: b }
            }
            24 => DensityBounds {
                min: -8.0,
                max: 8.0,
            },
            _ => DensityBounds::UNKNOWN,
        };
        cache[idx] = Some(result);
        result
    }

    fn spline_bounds(
        &self,
        idx: usize,
        x: i32,
        min_y: i32,
        max_y: i32,
        z: i32,
        node_cache: &mut [Option<DensityBounds>],
        spline_cache: &mut [Option<DensityBounds>],
    ) -> DensityBounds {
        if idx >= self.splines.len() {
            return DensityBounds::UNKNOWN;
        }
        if let Some(v) = spline_cache[idx] {
            return v;
        }
        let result = match &self.splines[idx] {
            SplineNode::Constant(v) => DensityBounds::point(*v as f64),
            SplineNode::Multipoint {
                coordinate,
                locations,
                derivatives,
                values,
            } => {
                if locations.is_empty()
                    || locations.len() != derivatives.len()
                    || locations.len() != values.len()
                {
                    DensityBounds::UNKNOWN
                } else {
                    let input =
                        self.node_bounds(*coordinate, x, min_y, max_y, z, node_cache, spline_cache);
                    if !input.min.is_finite() || !input.max.is_finite() {
                        return DensityBounds::UNKNOWN;
                    }
                    let mut result: Option<DensityBounds> = None;
                    let mut include = |r: DensityBounds| {
                        result = Some(result.map(|v| v.hull(r)).unwrap_or(r));
                    };
                    if input.min < locations[0] as f64 {
                        let v = self.spline_bounds(
                            values[0],
                            x,
                            min_y,
                            max_y,
                            z,
                            node_cache,
                            spline_cache,
                        );
                        let delta = DensityBounds {
                            min: input.min - locations[0] as f64,
                            max: (input.max.min(locations[0] as f64) - locations[0] as f64)
                                .min(0.0),
                        };
                        include(v.add(DensityBounds::point(derivatives[0] as f64).mul(delta)));
                    }
                    for i in 0..locations.len().saturating_sub(1) {
                        let x0 = locations[i] as f64;
                        let x1 = locations[i + 1] as f64;
                        if input.max < x0 || input.min > x1 {
                            continue;
                        }
                        let y0 = self.spline_bounds(
                            values[i],
                            x,
                            min_y,
                            max_y,
                            z,
                            node_cache,
                            spline_cache,
                        );
                        let y1 = self.spline_bounds(
                            values[i + 1],
                            x,
                            min_y,
                            max_y,
                            z,
                            node_cache,
                            spline_cache,
                        );
                        let dx = x1 - x0;
                        let dy = y1.sub(y0);
                        let a = DensityBounds::point(derivatives[i] as f64 * dx).sub(dy);
                        let b = DensityBounds::point(-(derivatives[i + 1] as f64) * dx).add(dy);
                        include(
                            y0.hull(y1)
                                .add(a.mul(DensityBounds {
                                    min: 0.0,
                                    max: 4.0 / 27.0,
                                }))
                                .add(b.mul(DensityBounds {
                                    min: -4.0 / 27.0,
                                    max: 0.0,
                                })),
                        );
                    }
                    let last = locations.len() - 1;
                    if input.max > locations[last] as f64 {
                        let v = self.spline_bounds(
                            values[last],
                            x,
                            min_y,
                            max_y,
                            z,
                            node_cache,
                            spline_cache,
                        );
                        let delta = DensityBounds {
                            min: (input.min.max(locations[last] as f64) - locations[last] as f64)
                                .max(0.0),
                            max: input.max - locations[last] as f64,
                        };
                        include(v.add(DensityBounds::point(derivatives[last] as f64).mul(delta)));
                    }
                    result.unwrap_or(DensityBounds::UNKNOWN)
                }
            }
        };
        spline_cache[idx] = Some(result);
        result
    }

    fn pointwise_node(&self, idx: usize, nodes: &mut [bool], splines: &mut [bool]) -> bool {
        if idx >= self.nodes.len() {
            return false;
        }
        if nodes[idx] {
            return true;
        }
        nodes[idx] = true;
        let n = self.nodes[idx];
        match n.op {
            11 | 12 | 19 | 20 | 21 => false,
            2 => self.pointwise_node(n.a[1] as usize, nodes, splines),
            3 => {
                self.pointwise_node(n.a[1] as usize, nodes, splines)
                    && self.pointwise_node(n.a[2] as usize, nodes, splines)
            }
            4 => self.pointwise_node(n.a[0] as usize, nodes, splines),
            5 => {
                self.pointwise_node(n.a[0] as usize, nodes, splines)
                    && self.pointwise_node(n.a[1] as usize, nodes, splines)
                    && self.pointwise_node(n.a[2] as usize, nodes, splines)
            }
            9 => {
                self.pointwise_node(n.a[0] as usize, nodes, splines)
                    && self.pointwise_node(n.a[3] as usize, nodes, splines)
                    && self.pointwise_node(n.a[4] as usize, nodes, splines)
            }
            10 => {
                self.pointwise_node(n.a[0] as usize, nodes, splines)
                    && (n.a[2] < 0.0 || self.pointwise_node(n.a[2] as usize, nodes, splines))
            }
            13 => {
                self.pointwise_node(n.a[0] as usize, nodes, splines)
                    && self.pointwise_node(n.a[1] as usize, nodes, splines)
            }
            17 => self.pointwise_spline(n.a[0] as usize, nodes, splines),
            23 => self.pointwise_node(n.a[0] as usize, nodes, splines),
            _ => true,
        }
    }

    fn pointwise_spline(&self, idx: usize, nodes: &mut [bool], splines: &mut [bool]) -> bool {
        if idx >= self.splines.len() {
            return false;
        }
        if splines[idx] {
            return true;
        }
        splines[idx] = true;
        match &self.splines[idx] {
            SplineNode::Constant(_) => true,
            SplineNode::Multipoint {
                coordinate, values, ..
            } => {
                self.pointwise_node(*coordinate, nodes, splines)
                    && values
                        .iter()
                        .all(|&v| self.pointwise_spline(v, nodes, splines))
            }
        }
    }
}
