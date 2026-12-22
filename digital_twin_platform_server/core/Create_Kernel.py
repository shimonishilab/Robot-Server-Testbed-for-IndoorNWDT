from sklearn.gaussian_process.kernels import Kernel, StationaryKernelMixin, NormalizedKernelMixin, RBF, Hyperparameter,ExpSineSquared, ConstantKernel as C
import numpy as np
from scipy.optimize import fmin_l_bfgs_b
'''
# 自定义优化函数
def custom_optimizer(obj_func, initial_theta, bounds):
    """
    Custom optimizer using L-BFGS-B algorithm.
    
    Parameters:
    - obj_func: The objective function to minimize.
    - initial_theta: Initial guess for the parameters.
    - bounds: Bounds on the parameters.
    
    Returns:
    - opt_theta: Optimal parameters found by L-BFGS-B.
    - opt_func_val: Value of the objective function at the optimum.
    """
    opt_results = fmin_l_bfgs_b(obj_func, x0=initial_theta, bounds=bounds, maxiter=100, approx_grad=
        False)
    opt_theta = opt_results[0]
    opt_func_val = opt_results[1]
    return opt_theta, opt_func_val'''

# 自定义时空核
class SpatioTemporalKernel(Kernel, StationaryKernelMixin, NormalizedKernelMixin):
    def __init__(self, length_scale_space=1.0, length_scale_time=1.0, sigma_0=1.0):
        self.length_scale_space = length_scale_space
        self.length_scale_time = length_scale_time
        self.sigma_0 = sigma_0

    @property
    def hyperparameters(self):
    # (lower_bound, upper_bound)
        '''
        return [Hyperparameter(
                    "length_scale_space", "numeric", (5, 5)),
                Hyperparameter(
                    "length_scale_time", "numeric", (120,120)),
                Hyperparameter(
                    "sigma_0", "numeric", (0.5, 0.5))]
        '''
        #下限为 0 ，会被视为无限值
        return [Hyperparameter(
                    "length_scale_space", "numeric", (self.length_scale_space, self.length_scale_space),fixed=True),
                Hyperparameter(
                    "length_scale_time", "numeric", (self.length_scale_time, self.length_scale_time),fixed=True),
                Hyperparameter(
                    "sigma_0", "numeric", (self.sigma_0, self.sigma_0),fixed=True)] 

    
    def __call__(self, X, Y=None, eval_gradient=False):
        # Assuming the last column of X is the time dimension
        if Y is None:
            Y = X
        
        # Spatial distance
        #d_space = np.sqrt(((X[:, :-1] - Y[:, :-1])**2).sum(axis=1))
        #d_space = np.linalg.norm(X[:, :-1][:, np.newaxis] - Y[:, :-1], axis=2)
        d_space = np.sqrt(((X[:, np.newaxis, :-1] - Y[np.newaxis, :, :-1]) ** 2).sum(-1))

        # Time distance
        d_time = np.abs(X[:, -1][:, np.newaxis] - Y[:, -1][np.newaxis, :])
        #d_time = np.abs(X[:, -1][:, np.newaxis] - Y[:, -1])
        #print(X[:, -1][np.newaxis, :],":",Y[:, -1][np.newaxis, :])

        # Decay function
        decay_factor = 1 
                        #+ 0.01 * d_time

        # Compute the kernel
        K = self.sigma_0 ** 2 * np.exp(-d_space**2 / (2 * self.length_scale_space ** 2)) * np.exp(-d_time / self.length_scale_time) * decay_factor
        #K = self.sigma_0 ** 2 * np.exp(-d_space**2 / (2 * self.length_scale_space ** 2))
        '''
        if eval_gradient:
            # 梯度的计算
            grad_length_scale_space = K * (d_space**2) / (self.length_scale_space ** 3)
            grad_length_scale_time = K * d_time / (self.length_scale_time ** 2)
            grad_sigma_0 = 2 * K / self.sigma_0
            # 将梯度按参数排列成矩阵
            gradients = np.stack([grad_length_scale_space, grad_length_scale_time, grad_sigma_0], axis=2)
            return K, gradients
        
        print("space:",self.length_scale_space)
        print("time:",self.length_scale_time)
        print("sigma_0:",self.sigma_0)'''
        return K
    
    def diag(self, X):
        return np.full(X.shape[0], self.sigma_0 ** 2)

    def is_stationary(self):
        return True


    def diag(self, X):
        # 返回对角线上的值，所有样本点的sigma值
        return np.full(X.shape[0], self.sigma_0)

    def is_stationary(self):
        # 如果核函数不依赖于X的绝对值，只依赖于X之间的差值，则为静止的
        return True


